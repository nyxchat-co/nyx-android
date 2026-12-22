package com.nyx.nyxchat.ui.whistles.directory

import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.whistle.model.OrgDirectory
import com.nyx.nyxchat.domain.whistle.model.Organization
import com.nyx.nyxchat.domain.whistle.usecase.ObserveOrgDirectoryUseCase
import com.nyx.nyxchat.domain.whistle.usecase.RefreshOrgDirectoryUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.whistles.WhistleError
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Tests for the organisation directory: what reaches the list, how search and the facet filters
 * narrow it, and which failure produces which of the three distinct states — a full-screen
 * error, an offline hint over a cached list, or a signature rejection that must not be dressed up
 * as either.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OrgDirectoryViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val observeOrgDirectoryUseCase: ObserveOrgDirectoryUseCase = mock()
    private val refreshOrgDirectoryUseCase: RefreshOrgDirectoryUseCase = mock()
    private val navigationHandler: NavigationHandler = mock()

    private val directoryFlow = MutableStateFlow<OrgDirectory?>(null)

    private companion object {
        const val NEWS_ID = "org_demo_news"
        const val NGO_ID = "org_watchdog"
        const val PAUSED_ID = "org_paused"
    }

    private fun viewModel() = OrgDirectoryViewModel(
        observeOrgDirectoryUseCase = observeOrgDirectoryUseCase,
        refreshOrgDirectoryUseCase = refreshOrgDirectoryUseCase,
        navigationHandler = navigationHandler,
    )

    private suspend fun givenDirectory(vararg orgs: Organization) {
        whenever(observeOrgDirectoryUseCase()).thenReturn(directoryFlow)
        whenever(refreshOrgDirectoryUseCase(any())).thenReturn(Result.Success(directory(*orgs)))
        directoryFlow.value = directory(*orgs)
    }

    @Test
    fun `should list every organisation when the directory emits`() = runTest {
        // Given
        givenDirectory(news(), ngo(), paused())

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertFalse(state.isLoading)
        assertEquals(listOf(NEWS_ID, NGO_ID, PAUSED_ID), state.organizations.map { it.id })
        assertEquals(listOf(NEWS_ID, PAUSED_ID, NGO_ID), state.visibleOrganizations.map { it.id })
    }

    @Test
    fun `should stay loading while the directory has never verified`() = runTest {
        // Given a stream that has emitted nothing but null, and a refresh still in flight
        whenever(observeOrgDirectoryUseCase()).thenReturn(directoryFlow)
        whenever(refreshOrgDirectoryUseCase(any())).thenReturn(Result.Success(directory()))

        // When
        val vm = viewModel()

        // Then — before the refresh settles, an empty screen must not read as an empty directory
        assertTrue(vm.uiState.first().isLoading)
    }

    @Test
    fun `should offer no facets while the directory is below eight organisations`() = runTest {
        // Given
        givenDirectory(news(), ngo(), paused())

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then
        assertEquals(OrgFacets(), vm.uiState.first().facets)
    }

    @Test
    fun `should offer each facet with counts once there are eight organisations`() = runTest {
        // Given
        givenDirectory(*eight())

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then — kinds in the fixed order, topics in the vocabulary order, the rest sorted
        val facets = vm.uiState.first().facets
        assertEquals(
            listOf("media" to 2, "ngo" to 2, "public_body" to 1, "company" to 1, "union" to 1, "legal" to 1),
            facets.kinds.map { it.key to it.count },
        )
        assertEquals(
            listOf("corruption" to 2, "finance" to 2, "health" to 1, "labour" to 1, "justice_police" to 1, "politics" to 1),
            facets.topics.map { it.key to it.count },
        )
        assertEquals(listOf("de" to 2, "en" to 4, "sr" to 4), facets.languages.map { it.key to it.count })
        assertEquals(listOf("BA" to 1, "DE" to 2, "RS" to 3), facets.countries.map { it.key to it.count })
    }

    @Test
    fun `should leave out a facet that tells nothing apart or that the app cannot name`() = runTest {
        // Given eight organisations of one kind, one language, no country, and topics from a newer directory
        givenDirectory(*(1..8).map { organization("org_$it", "Org $it", "", kind = "ngo", topics = listOf("telepathy")) }.toTypedArray())

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then
        val facets = vm.uiState.first().facets
        assertTrue(facets.kinds.isEmpty())
        assertTrue(facets.topics.isEmpty())
        assertTrue(facets.languages.isEmpty())
        assertTrue(facets.countries.isEmpty())
        assertFalse(facets.hasSheetFacets)
    }

    @Test
    fun `should combine facets with and and values within a facet with or`() = runTest {
        // Given
        givenDirectory(*eight())
        val cases = listOf(
            Choice(kinds = setOf("media")) to listOf("alpha", "bravo"),
            Choice(kinds = setOf("media", "ngo")) to listOf("alpha", "bravo", "charlie", "delta"),
            Choice(topics = setOf("finance")) to listOf("bravo", "charlie"),
            Choice(kinds = setOf("media"), topics = setOf("finance")) to listOf("bravo"),
            Choice(languages = setOf("sr")) to listOf("bravo", "charlie", "delta", "hotel"),
            Choice(languages = setOf("de", "sr")) to listOf("bravo", "charlie", "delta", "echo", "foxtrot", "hotel"),
            Choice(countries = setOf("RS")) to listOf("alpha", "bravo", "hotel"),
            Choice(countries = setOf("RS"), languages = setOf("en")) to listOf("alpha", "bravo"),
            Choice(topics = setOf("corruption"), countries = setOf("BA")) to emptyList(),
        )

        cases.forEach { (choice, expected) ->
            // When
            val vm = viewModel()
            advanceUntilIdle()
            choice.kinds.forEach(vm::onKindToggled)
            choice.topics.forEach(vm::onTopicToggled)
            choice.languages.forEach(vm::onLanguageToggled)
            choice.countries.forEach(vm::onCountryToggled)
            advanceUntilIdle()

            // Then
            assertEquals("$choice", expected, vm.uiState.first().visibleOrganizations.map { it.id }.sorted())
        }
    }

    @Test
    fun `should list verified organisations first and each group by name`() = runTest {
        // Given an unverified organisation whose name sorts first
        givenDirectory(organization("org_aardvark", "Aardvark", "", verified = false), organization("org_zulu", "zulu", ""), organization("org_mike", "Mike", ""))

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then
        assertEquals(listOf("org_mike", "org_zulu", "org_aardvark"), vm.uiState.first().visibleOrganizations.map { it.id })
    }

    @Test
    fun `should drop a chosen value once it has left the directory`() = runTest {
        // Given
        givenDirectory(*eight())
        val vm = viewModel()
        advanceUntilIdle()
        vm.onTopicToggled("health")
        advanceUntilIdle()

        // When the next document no longer carries that topic
        directoryFlow.value = directory(*eight().map { it.copy(topics = emptyList()) }.toTypedArray())
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertTrue(state.selection.topics.isEmpty())
        assertEquals(8, state.visibleOrganizations.size)
    }

    @Test
    fun `should clear the sheet filters and keep the kind chips`() = runTest {
        // Given
        givenDirectory(*eight())
        val vm = viewModel()
        advanceUntilIdle()
        vm.onKindToggled("media")
        vm.onTopicToggled("finance")
        vm.onCountryToggled("RS")
        advanceUntilIdle()

        // When
        vm.onSheetFiltersCleared()
        advanceUntilIdle()

        // Then
        val selection = vm.uiState.first().selection
        assertEquals(setOf("media"), selection.kinds)
        assertEquals(0, selection.sheetCount)
    }

    @Test
    fun `should narrow the list to organisations matching the search query`() = runTest {
        // Given
        givenDirectory(news(), ngo(), paused())
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onSearchQueryChanged("procurement")
        advanceUntilIdle()

        // Then — the query matched the description, not the name
        assertEquals(listOf(NEWS_ID), vm.uiState.first().visibleOrganizations.map { it.id })
    }

    @Test
    fun `should match the search query against the name too`() = runTest {
        // Given
        givenDirectory(news(), ngo(), paused())
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onSearchQueryChanged("watch")
        advanceUntilIdle()

        // Then
        assertEquals(listOf(NGO_ID), vm.uiState.first().visibleOrganizations.map { it.id })
    }

    @Test
    fun `should report no matches rather than an empty directory when the filters exclude everyone`() = runTest {
        // Given
        givenDirectory(news(), ngo(), paused())
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onSearchQueryChanged("nothing matches this")
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertTrue(state.showNoMatches)
        assertFalse(state.showEmptyDirectory)
    }

    @Test
    fun `should read as an empty directory when every organisation is paused`() = runTest {
        givenDirectory(paused())

        val vm = viewModel()
        advanceUntilIdle()

        assertTrue(vm.uiState.first().showEmptyDirectory)
    }

    @Test
    fun `should flag an organisation that is not accepting whistles`() = runTest {
        // Given
        givenDirectory(news(), paused())

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then
        val organizations = vm.uiState.first().organizations.associateBy { it.id }
        assertTrue(organizations.getValue(NEWS_ID).active)
        assertFalse(organizations.getValue(PAUSED_ID).active)
    }

    @Test
    fun `should show the offline hint when a refresh fails but a verified list is cached`() = runTest {
        // Given a cached document, and a refresh that cannot reach the mediator
        whenever(observeOrgDirectoryUseCase()).thenReturn(directoryFlow)
        whenever(refreshOrgDirectoryUseCase(any()))
            .thenReturn(Result.Error(AppError.DirectoryUnavailable()))
        directoryFlow.value = directory(news())

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertEquals(WhistleError.DIRECTORY_UNAVAILABLE, state.error)
        assertTrue(state.showErrorBanner)
        assertTrue(state.showOfflineHint)
        assertFalse(state.showFullScreenError)
        assertEquals(1, state.visibleOrganizations.size)
    }

    @Test
    fun `should take over the screen when a refresh fails and nothing is cached`() = runTest {
        // Given
        whenever(observeOrgDirectoryUseCase()).thenReturn(directoryFlow)
        whenever(refreshOrgDirectoryUseCase(any()))
            .thenReturn(Result.Error(AppError.DirectoryUnavailable()))

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertFalse(state.isLoading)
        assertTrue(state.showFullScreenError)
        assertFalse(state.showErrorBanner)
        assertEquals(WhistleError.DIRECTORY_UNAVAILABLE, state.error)
    }

    @Test
    fun `should keep a rejected signature out of the offline hint`() = runTest {
        // Given a cached list plus a document that arrived and did not verify
        whenever(observeOrgDirectoryUseCase()).thenReturn(directoryFlow)
        whenever(refreshOrgDirectoryUseCase(any()))
            .thenReturn(Result.Error(AppError.DirectorySignatureInvalid()))
        directoryFlow.value = directory(news())

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then — the banner shows, but not as "you are offline", and no retry is offered
        val state = vm.uiState.first()
        assertEquals(WhistleError.SIGNATURE_INVALID, state.error)
        assertTrue(state.showErrorBanner)
        assertFalse(state.showOfflineHint)
        assertFalse(state.error!!.isRetryable)
    }

    @Test
    fun `should keep an expired directory out of the offline hint but offer a retry`() = runTest {
        // Given a cached list plus a document that verified but is past its expiry
        whenever(observeOrgDirectoryUseCase()).thenReturn(directoryFlow)
        whenever(refreshOrgDirectoryUseCase(any()))
            .thenReturn(Result.Error(AppError.DirectoryExpired()))
        directoryFlow.value = directory(news())

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertEquals(WhistleError.DIRECTORY_EXPIRED, state.error)
        assertTrue(state.showErrorBanner)
        assertFalse(state.showOfflineHint)
        assertTrue(state.error!!.isRetryable)
    }

    @Test
    fun `should map an unrecognised failure to the generic message`() = runTest {
        // Given
        whenever(observeOrgDirectoryUseCase()).thenReturn(directoryFlow)
        whenever(refreshOrgDirectoryUseCase(any()))
            .thenReturn(Result.Error(AppError.UnknownError()))

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then
        assertEquals(WhistleError.GENERIC, vm.uiState.first().error)
    }

    @Test
    fun `should clear the error once a document verifies`() = runTest {
        // Given a first refresh that failed with nothing cached
        whenever(observeOrgDirectoryUseCase()).thenReturn(directoryFlow)
        whenever(refreshOrgDirectoryUseCase(any()))
            .thenReturn(Result.Error(AppError.DirectoryUnavailable()))
        val vm = viewModel()
        advanceUntilIdle()
        assertEquals(WhistleError.DIRECTORY_UNAVAILABLE, vm.uiState.first().error)

        // When a document finally arrives
        directoryFlow.value = directory(news())
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertNull(state.error)
        assertEquals(1, state.organizations.size)
    }

    @Test
    fun `should revalidate without forcing on first show and force on pull to refresh`() = runTest {
        // Given
        givenDirectory(news())
        val vm = viewModel()
        advanceUntilIdle()

        // Then — the repository's own throttle decides whether the first call costs a request
        verify(refreshOrgDirectoryUseCase).invoke(eq(false))

        // When
        vm.onRefresh()
        advanceUntilIdle()

        // Then
        verify(refreshOrgDirectoryUseCase).invoke(eq(true))
    }

    @Test
    fun `should drop a filter whose topic has left the directory`() = runTest {
        // Given a filter on a topic only one organisation carries
        givenDirectory(*eight())
        val vm = viewModel()
        advanceUntilIdle()
        vm.onTopicToggled("labour")
        advanceUntilIdle()
        assertEquals(setOf("labour"), vm.uiState.first().selection.topics)

        // When that organisation leaves and the directory is too small to offer filters
        directoryFlow.value = directory(*eight().filter { it.id != "echo" }.toTypedArray())
        advanceUntilIdle()

        // Then the filter goes with it, rather than silently emptying the list
        val state = vm.uiState.first()
        assertTrue(state.selection.topics.isEmpty())
        assertEquals(7, state.visibleOrganizations.size)
    }

    @Test
    fun `should navigate to the organisation detail when a row is tapped`() = runTest {
        // Given
        givenDirectory(news())
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onOrganizationClicked(NEWS_ID)

        // Then
        verify(navigationHandler).navigate(eq(Destinations.orgDetailRoute(NEWS_ID)), any())
    }

    @Test
    fun `should ignore a tap carrying no organisation id`() = runTest {
        // Given
        givenDirectory(news())
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onOrganizationClicked("")

        // Then
        verify(navigationHandler, org.mockito.kotlin.never()).navigate(any(), any())
    }

    private fun directory(vararg orgs: Organization) = OrgDirectory(
        version = 1,
        generatedAt = "2026-08-23T10:00:00Z",
        expiresAt = 1_790_071_200_000L,
        orgs = orgs.toList(),
        keyId = "anchor-1",
    )

    private fun news() = organization(
        id = NEWS_ID,
        name = "Demo News",
        description = "An investigative desk covering public procurement.",
        kind = "media",
        topics = listOf("corruption", "public_procurement"),
        languages = listOf("en", "sr"),
    )

    private fun ngo() = organization(
        id = NGO_ID,
        name = "Watchdog",
        description = "Tracks local government spending.",
        kind = "ngo",
        languages = listOf("sr"),
    )

    private fun paused() = organization(
        id = PAUSED_ID,
        name = "Northern Labour Bureau",
        description = "Workplace safety reporting.",
        kind = "union",
        topics = listOf("labour"),
        languages = listOf("en", "de"),
        active = false,
    )

    /** Eight organisations spread over every facet; "golf" is the one that is not verified. */
    private fun eight() = arrayOf(
        organization("alpha", "Alpha", "", kind = "media", topics = listOf("corruption"), languages = listOf("en"), countries = listOf("RS")),
        organization("bravo", "bravo", "", kind = "media", topics = listOf("corruption", "finance"), languages = listOf("en", "sr"), countries = listOf("RS")),
        organization("charlie", "Charlie", "", kind = "ngo", topics = listOf("finance"), languages = listOf("sr"), countries = listOf("BA")),
        organization("delta", "Delta", "", kind = "ngo", topics = listOf("health"), languages = listOf("sr")),
        organization("echo", "Echo", "", kind = "union", topics = listOf("labour"), languages = listOf("de"), countries = listOf("DE")),
        organization("foxtrot", "Foxtrot", "", kind = "company", languages = listOf("de", "en"), countries = listOf("DE")),
        organization("golf", "Golf", "", kind = "legal", topics = listOf("justice_police"), languages = listOf("en"), verified = false),
        organization("hotel", "Hotel", "", kind = "public_body", topics = listOf("politics"), languages = listOf("sr"), countries = listOf("RS")),
    )

    private data class Choice(
        val kinds: Set<String> = emptySet(),
        val topics: Set<String> = emptySet(),
        val languages: Set<String> = emptySet(),
        val countries: Set<String> = emptySet(),
    )

    private fun organization(
        id: String,
        name: String,
        description: String,
        kind: String = "media",
        topics: List<String> = emptyList(),
        languages: List<String> = listOf("en"),
        countries: List<String> = emptyList(),
        verified: Boolean = true,
        active: Boolean = true,
    ) = Organization(
        id = id,
        name = name,
        description = description,
        kind = kind,
        topics = topics,
        did = "did:peer:$id",
        logoUrl = null,
        website = null,
        verified = verified,
        verification = null,
        languages = languages,
        countries = countries,
        responseTimeHint = null,
        active = active,
        policyUrl = null,
        retentionDays = null,
    )
}
