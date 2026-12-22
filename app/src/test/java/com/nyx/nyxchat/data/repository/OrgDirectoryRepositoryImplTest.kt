package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.directory.CachedDirectory
import com.nyx.nyxchat.data.directory.DirectoryFetch
import com.nyx.nyxchat.data.directory.OrgDirectoryCache
import com.nyx.nyxchat.data.directory.OrgDirectoryDataSource
import com.nyx.nyxchat.data.directory.VerifiedDirectoryDocument
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.whistle.model.OrgDirectory
import com.nyx.nyxchat.domain.whistle.model.Organization
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

/**
 * Unit tests for [OrgDirectoryRepositoryImpl] — caching, throttling and rollback protection.
 *
 * Rollback is the one with teeth: the repository is the only place that remembers the highest
 * version this device has ever verified, and if it stops handing that number to the data source, a
 * mediator can replay an old but validly signed document to bring a suspended organisation back.
 */
class OrgDirectoryRepositoryImplTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val dataSource: OrgDirectoryDataSource = mock()
    private val cache: OrgDirectoryCache = mock()

    /**
     * Stands in for EncryptedSharedPreferences, holding the rollback floor across "processes".
     *
     * A real map rather than a stub return: the floor is only meaningful if a write is visible to
     * the next read, and several tests below turn on exactly that.
     */
    private val storedPreferences = mutableMapOf<String, Long>()
    private val userPreferences: UserPreferences = mock<UserPreferences>().also { prefs ->
        whenever(prefs.getLong(any(), any())).thenAnswer { invocation ->
            storedPreferences[invocation.getArgument<String>(0)] ?: invocation.getArgument<Long>(1)
        }
        whenever(prefs.saveLong(any(), any())).thenAnswer { invocation ->
            storedPreferences[invocation.getArgument<String>(0)] = invocation.getArgument(1)
            Unit
        }
    }

    private var now = NOW

    private fun repository() = OrgDirectoryRepositoryImpl(dataSource, cache, userPreferences) { now }

    // seeding

    @Test
    fun `should emit nothing when there is no cached directory`() = runTest {
        // Given
        whenever(cache.load()).thenReturn(null)

        // When
        val emitted = repository().observeDirectory().first()

        // Then
        assertNull(emitted)
        verifyNoInteractions(dataSource)
    }

    @Test
    fun `should emit the cached directory on first subscription`() = runTest {
        // Given
        whenever(cache.load()).thenReturn(cached(version = 7L))

        // When
        val emitted = repository().observeDirectory().first()

        // Then the list renders offline, without a network call
        assertEquals(7L, emitted?.version)
        verifyNoInteractions(dataSource)
    }

    @Test
    fun `should read the cache once even across several subscriptions`() = runTest {
        // Given
        whenever(cache.load()).thenReturn(cached(version = 7L))
        val repository = repository()

        // When
        repository.observeDirectory().first()
        repository.observeDirectory().first()

        // Then re-verifying a document on every screen open is real work nobody asked for
        verify(cache, org.mockito.kotlin.times(1)).load()
    }

    // refresh

    @Test
    fun `should store and publish a freshly verified directory`() = runTest {
        // Given
        whenever(cache.load()).thenReturn(null)
        val document = document(version = 9L)
        whenever(dataSource.fetchDirectory(anyOrNull(), any()))
            .thenReturn(Result.Success(DirectoryFetch.Fetched(document, ETAG)))
        val repository = repository()

        // When
        val result = repository.refresh(force = false)

        // Then
        assertEquals(9L, (result as Result.Success).data.version)
        assertEquals(9L, repository.observeDirectory().first()?.version)
        verify(cache).store(eq(document), eq(ETAG), any())
    }

    @Test
    fun `should revalidate with the cached ETag`() = runTest {
        // Given
        whenever(cache.load()).thenReturn(cached(version = 7L, etag = ETAG))
        whenever(dataSource.fetchDirectory(anyOrNull(), any()))
            .thenReturn(Result.Success(DirectoryFetch.NotModified))

        // When
        repository().refresh(force = true)

        // Then
        verify(dataSource).fetchDirectory(eq(ETAG), any())
    }

    @Test
    fun `should keep the cached directory when the mediator reports not modified`() = runTest {
        // Given
        whenever(cache.load()).thenReturn(cached(version = 7L, etag = ETAG))
        whenever(dataSource.fetchDirectory(anyOrNull(), any()))
            .thenReturn(Result.Success(DirectoryFetch.NotModified))

        // When
        val result = repository().refresh(force = true)

        // Then nothing is rewritten and the cached document is the answer
        assertEquals(7L, (result as Result.Success).data.version)
        verify(cache, never()).store(any(), anyOrNull(), any())
    }

    @Test
    fun `should skip a second refresh inside the throttle window`() = runTest {
        // Given a cache written just now
        whenever(cache.load()).thenReturn(cached(version = 7L, fetchedAt = NOW))
        val repository = repository()

        // When
        val result = repository.refresh(force = false)

        // Then the whistles protocol caps revalidation at once every 15 minutes
        assertEquals(7L, (result as Result.Success).data.version)
        verifyNoInteractions(dataSource)
    }

    @Test
    fun `should refresh inside the throttle window when the user forces it`() = runTest {
        // Given
        whenever(cache.load()).thenReturn(cached(version = 7L, fetchedAt = NOW))
        whenever(dataSource.fetchDirectory(anyOrNull(), any()))
            .thenReturn(Result.Success(DirectoryFetch.Fetched(document(version = 8L), ETAG)))

        // When
        val result = repository().refresh(force = true)

        // Then
        assertEquals(8L, (result as Result.Success).data.version)
    }

    @Test
    fun `should refresh once the throttle window has passed`() = runTest {
        // Given a cache from an hour ago
        val anHourAgo = NOW - 60L * 60L * 1000L
        whenever(cache.load()).thenReturn(cached(version = 7L, fetchedAt = anHourAgo))
        whenever(dataSource.fetchDirectory(anyOrNull(), any()))
            .thenReturn(Result.Success(DirectoryFetch.Fetched(document(version = 8L), ETAG)))

        // When
        val result = repository().refresh(force = false)

        // Then
        assertEquals(8L, (result as Result.Success).data.version)
    }

    @Test
    fun `should not answer from the throttle window with an expired cache`() = runTest {
        // Given a cache fetched a minute ago whose expires_at has since passed the skew
        now = NOW + 32L * DAY_MS
        whenever(cache.load()).thenReturn(cached(version = 7L, fetchedAt = now - 60_000L))
        whenever(dataSource.fetchDirectory(anyOrNull(), any()))
            .thenReturn(Result.Error(AppError.DirectoryExpired()))

        // When
        val result = repository().refresh(force = false)

        // Then the mediator is asked again instead of the stale list being the answer
        assertTrue((result as Result.Error).exception is AppError.DirectoryExpired)
        verify(dataSource).fetchDirectory(anyOrNull(), any())
    }

    @Test
    fun `should surface a fetch failure unchanged`() = runTest {
        // Given
        whenever(cache.load()).thenReturn(null)
        whenever(dataSource.fetchDirectory(anyOrNull(), any()))
            .thenReturn(Result.Error(AppError.DirectoryUnavailable()))

        // When
        val result = repository().refresh(force = false)

        // Then
        assertTrue((result as Result.Error).exception is AppError.DirectoryUnavailable)
    }

    // expiry

    @Test
    fun `should refuse a not modified answer over an expired cache and still emit the cached list`() = runTest {
        // Given a cached list that has lapsed
        now = NOW + 32L * DAY_MS
        whenever(cache.load()).thenReturn(cached(version = 7L, etag = ETAG))
        whenever(dataSource.fetchDirectory(anyOrNull(), any()))
            .thenReturn(Result.Success(DirectoryFetch.NotModified))
        val repository = repository()

        // When the mediator says nothing newer exists
        val result = repository.refresh(force = true)

        // Then open threads keep their organisation DIDs, but no new whistle is offered
        assertTrue((result as Result.Error).exception is AppError.DirectoryExpired)
        assertEquals(7L, repository.observeDirectory().first()?.version)
    }

    @Test
    fun `should neither cache an expired fetch nor raise the rollback floor`() = runTest {
        // Given a good cached list and a fetch the data source refused as expired
        whenever(cache.load()).thenReturn(cached(version = 7L))
        whenever(dataSource.fetchDirectory(anyOrNull(), any()))
            .thenReturn(Result.Error(AppError.DirectoryExpired()))
        val repository = repository()

        // When
        val result = repository.refresh(force = true)

        // Then the last good list stays and the floor is where the cache left it
        assertTrue((result as Result.Error).exception is AppError.DirectoryExpired)
        assertEquals(7L, repository.observeDirectory().first()?.version)
        verify(cache, never()).store(any(), anyOrNull(), any())
        assertEquals(7L, storedPreferences[UserPreferences.KEY_DIRECTORY_MIN_VERSION])
    }

    // rollback protection

    @Test
    fun `should hand the cached version to the data source as the rollback floor`() = runTest {
        // Given a device that has already verified version 7
        whenever(cache.load()).thenReturn(cached(version = 7L))
        whenever(dataSource.fetchDirectory(anyOrNull(), any()))
            .thenReturn(Result.Success(DirectoryFetch.NotModified))

        // When
        repository().refresh(force = true)

        // Then anything older than 7 is refused before it can be rendered
        val minVersion = argumentCaptor<Long>()
        verify(dataSource).fetchDirectory(anyOrNull(), minVersion.capture())
        assertEquals(7L, minVersion.firstValue)
    }

    @Test
    fun `should raise the rollback floor after a newer document verifies`() = runTest {
        // Given
        whenever(cache.load()).thenReturn(cached(version = 7L))
        whenever(dataSource.fetchDirectory(anyOrNull(), any()))
            .thenReturn(Result.Success(DirectoryFetch.Fetched(document(version = 9L), ETAG)))
        val repository = repository()

        // When two forced refreshes happen back to back
        repository.refresh(force = true)
        repository.refresh(force = true)

        // Then the second one refuses anything below 9
        val minVersion = argumentCaptor<Long>()
        verify(dataSource, org.mockito.kotlin.times(2)).fetchDirectory(anyOrNull(), minVersion.capture())
        assertEquals(listOf(7L, 9L), minVersion.allValues)
    }

    @Test
    fun `should never lower the rollback floor`() = runTest {
        // Given a device at version 9 that is served an older document the data source accepted
        whenever(cache.load()).thenReturn(cached(version = 9L))
        whenever(dataSource.fetchDirectory(anyOrNull(), any()))
            .thenReturn(Result.Success(DirectoryFetch.Fetched(document(version = 5L), ETAG)))
        val repository = repository()

        // When
        repository.refresh(force = true)
        repository.refresh(force = true)

        // Then the floor stays at 9 rather than following the document down
        val minVersion = argumentCaptor<Long>()
        verify(dataSource, org.mockito.kotlin.times(2)).fetchDirectory(anyOrNull(), minVersion.capture())
        assertEquals(listOf(9L, 9L), minVersion.allValues)
    }

    @Test
    fun `should keep the rollback floor after the cache file is deleted`() = runTest {
        // Given a device that verified version 9 and then lost its cache - "clear cache", a
        // restore onto a new device, or anyone with filesystem access deleting one file
        whenever(cache.load()).thenReturn(cached(version = 9L))
        whenever(dataSource.fetchDirectory(anyOrNull(), any()))
            .thenReturn(Result.Success(DirectoryFetch.NotModified))
        repository().refresh(force = true)

        // When a fresh repository starts with nothing on disk
        whenever(cache.load()).thenReturn(null)
        repository().refresh(force = true)

        // Then the floor survives in the encrypted preference, so the rollback window a deleted
        // cache would otherwise reopen stays shut
        val minVersion = argumentCaptor<Long>()
        verify(dataSource, org.mockito.kotlin.times(2)).fetchDirectory(anyOrNull(), minVersion.capture())
        assertEquals(listOf(9L, 9L), minVersion.allValues)
    }

    @Test
    fun `should persist the floor as soon as a newer document verifies`() = runTest {
        // Given
        whenever(cache.load()).thenReturn(null)
        whenever(dataSource.fetchDirectory(anyOrNull(), any()))
            .thenReturn(Result.Success(DirectoryFetch.Fetched(document(version = 11L), ETAG)))

        // When
        repository().refresh(force = true)

        // Then
        verify(userPreferences).saveLong(eq(UserPreferences.KEY_DIRECTORY_MIN_VERSION), eq(11L))
    }

    @Test
    fun `should never write a lower floor than the one already stored`() = runTest {
        // Given a stored floor of 9 and a fetch that somehow returns an older document
        whenever(cache.load()).thenReturn(cached(version = 9L))
        whenever(dataSource.fetchDirectory(anyOrNull(), any()))
            .thenReturn(Result.Success(DirectoryFetch.Fetched(document(version = 5L), ETAG)))

        // When
        repository().refresh(force = true)

        // Then
        verify(userPreferences, never()).saveLong(eq(UserPreferences.KEY_DIRECTORY_MIN_VERSION), eq(5L))
    }

    @Test
    fun `should check a single entry against the persisted floor`() = runTest {
        // Given a stored floor with no cached document at all
        storedPreferences[UserPreferences.KEY_DIRECTORY_MIN_VERSION] = 12L
        whenever(cache.load()).thenReturn(null)
        whenever(dataSource.fetchOrganization(any(), any())).thenReturn(Result.Success(organization()))

        // When
        repository().getOrganization("org_demo_news")

        // Then the pre-open check is protected from a replayed entry document too
        verify(dataSource).fetchOrganization(eq("org_demo_news"), eq(12L))
    }

    // single entry

    @Test
    fun `should fetch a single entry live rather than answering from the cached list`() = runTest {
        // Given a cached list that still says the organisation is fine
        whenever(cache.load()).thenReturn(cached(version = 7L))
        whenever(dataSource.fetchOrganization(any(), any())).thenReturn(Result.Success(organization()))

        // When
        val result = repository().getOrganization("org_demo_news")

        // Then the pre-open check is the whole point: it has to hit the network
        assertEquals("org_demo_news", (result as Result.Success).data.id)
        verify(dataSource).fetchOrganization(eq("org_demo_news"), eq(7L))
    }

    @Test
    fun `should surface a single-entry failure rather than falling back to the cached list`() = runTest {
        // Given
        whenever(cache.load()).thenReturn(cached(version = 7L))
        whenever(dataSource.fetchOrganization(any(), any()))
            .thenReturn(Result.Error(AppError.DirectoryUnavailable()))

        // When
        val result = repository().getOrganization("org_demo_news")

        // Then an unreachable directory blocks the open; it never silently uses stale data
        assertTrue((result as Result.Error).exception is AppError.DirectoryUnavailable)
    }

    private fun organization(id: String = "org_demo_news", active: Boolean = true) = Organization(
        id = id,
        name = "Demo News",
        description = "",
        kind = "media",
        topics = emptyList(),
        did = "did:peer:2.Ez6LSdemo",
        logoUrl = null,
        website = null,
        verified = true,
        verification = null,
        languages = emptyList(),
        countries = emptyList(),
        responseTimeHint = null,
        active = active,
        policyUrl = null,
        retentionDays = null,
    )

    private fun directory(version: Long) = OrgDirectory(
        version = version,
        generatedAt = "2026-08-23T08:30:00Z",
        expiresAt = NOW + 30L * DAY_MS,
        orgs = listOf(organization()),
        keyId = "nyx-dir-dev-2026",
    )

    private fun document(version: Long) = VerifiedDirectoryDocument(directory(version), ByteArray(0))

    private fun cached(version: Long, etag: String? = ETAG, fetchedAt: Long = 0L) = CachedDirectory(
        document = document(version),
        etag = etag,
        fetchedAt = fetchedAt,
    )

    private companion object {
        const val ETAG = "\"sha256:2b1c0f\""
        const val DAY_MS = 24L * 60L * 60L * 1000L

        /** 2026-08-24T00:00:00Z, a day into the validity of the directories built here. */
        const val NOW = 1_787_529_600_000L
    }
}
