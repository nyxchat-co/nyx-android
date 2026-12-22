package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.directory.DirectoryClock
import com.nyx.nyxchat.data.directory.DirectoryFetch
import com.nyx.nyxchat.data.directory.OrgDirectoryCache
import com.nyx.nyxchat.data.directory.OrgDirectoryDataSource
import com.nyx.nyxchat.data.directory.OrgLogoMisses
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.whistle.model.OrgDirectory
import com.nyx.nyxchat.domain.whistle.model.Organization
import com.nyx.nyxchat.domain.whistle.repository.OrgDirectoryRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The signed organisation directory, cached on disk and verified on every hop
 * (`docs/protocols/whistles.md`, "Signed directory").
 *
 * The whole list is always fetched — the mediator never learns which entry a device cares about
 * until a whistle is actually opened, so there is no search endpoint to call and filtering happens
 * in the UI over the verified list.
 *
 * ### Rollback protection
 *
 * The highest version this device has ever verified is the floor every fetch is checked against,
 * so a mediator replaying an older — still validly signed — document cannot resurrect an
 * organisation that has since been suspended.
 *
 * That floor is held in **two** places and the effective value is the higher of them: the cached
 * document itself, and [UserPreferences] (EncryptedSharedPreferences). The preference is what
 * makes the guarantee real. The cache is a plain file in app storage, so anyone who can delete it
 * — including the user through "clear cache", and including an attacker with filesystem access —
 * could otherwise reset the floor to zero and reopen exactly the window this exists to close. The
 * preference is only ever raised, never lowered.
 *
 * ### Expiry
 *
 * A fetched document past its signed `expires_at` is refused with [AppError.DirectoryExpired]: it
 * is not cached and does not raise the floor. [refresh] never answers with an expired document,
 * a cached one included, but [observeDirectory] keeps emitting the last good list, because
 * threads that are already open read the organisation's DID from it.
 */
@Singleton
class OrgDirectoryRepositoryImpl @Inject constructor(
    private val dataSource: OrgDirectoryDataSource,
    private val cache: OrgDirectoryCache,
    private val userPreferences: UserPreferences,
    private val logoMisses: OrgLogoMisses = OrgLogoMisses(),
    private val clock: DirectoryClock,
) : OrgDirectoryRepository {

    private val directory = MutableStateFlow<OrgDirectory?>(null)

    /** Guards the seed-from-cache and the refresh so two collectors cannot race the cache. */
    private val mutex = Mutex()

    private var seeded = false
    private var etag: String? = null
    private var lastRefreshAt = 0L

    /**
     * The last verified directory.
     *
     * Seeded from disk on the first subscription rather than in the constructor: reading and
     * re-verifying a document is real work, and a user who never opens the directory screen should
     * never pay for it.
     */
    override fun observeDirectory(): Flow<OrgDirectory?> = directory.onStart { seedFromCache() }

    override suspend fun refresh(force: Boolean): Result<OrgDirectory> {
        seedFromCache()

        return mutex.withLock {
            val now = clock.now()
            val cached = directory.value

            if (!force && cached != null && !cached.isExpired(now) && now - lastRefreshAt < REFRESH_THROTTLE_MS) {
                // Inside the window the cached document *is* the answer caps revalidation at
                // once every 15 minutes unless the user asks for it. An expired one is not an
                // answer, so it goes back to the mediator whatever the window says.
                return@withLock Result.Success(cached)
            }

            when (val fetch = dataSource.fetchDirectory(etag, rollbackFloor())) {
                is Result.Success -> when (val outcome = fetch.data) {
                    is DirectoryFetch.NotModified -> {
                        lastRefreshAt = now
                        when {
                            cached == null ->
                                Result.Error(AppError.DirectoryUnavailable("Directory unchanged but nothing is cached"))

                            cached.isExpired(now) -> Result.Error(AppError.DirectoryExpired())
                            else -> Result.Success(cached)
                        }
                    }

                    is DirectoryFetch.Fetched -> {
                        val document = outcome.document
                        etag = outcome.etag
                        lastRefreshAt = now
                        raiseRollbackFloor(document.directory.version)
                        cache.store(document, outcome.etag, now)
                        logoMisses.clear()
                        directory.value = document.directory
                        Logger.d(TAG, "Directory refreshed to version ${document.directory.version}")
                        Result.Success(document.directory)
                    }
                }

                is Result.Error -> fetch
                is Result.Loading -> Result.Error(AppError.DirectoryUnavailable("Unexpected loading state"))
            }
        }
    }

    /**
     * Re-fetches and verifies one entry immediately before a whistle opens.
     *
     * There is deliberately no cache fallback. This call exists to catch an organisation that was
     * suspended since the list was cached, so answering it from the same stale list would defeat
     * its only purpose (`docs/protocols/whistles.md`, "Signed directory").
     */
    override suspend fun getOrganization(id: String): Result<Organization> {
        seedFromCache()
        return dataSource.fetchOrganization(id, rollbackFloor())
    }

    /**
     * Loads the cached document once per process, if there is one.
     *
     * A cache that no longer verifies has already been discarded by [OrgDirectoryCache.load]; the
     * repository simply starts empty in that case — but the persisted floor survives, so the next
     * fetch is still protected.
     */
    private suspend fun seedFromCache() {
        if (seeded) return
        mutex.withLock {
            if (seeded) return@withLock
            seeded = true

            val cached = cache.load() ?: return@withLock
            etag = cached.etag
            lastRefreshAt = cached.fetchedAt
            raiseRollbackFloor(cached.document.directory.version)
            directory.value = cached.document.directory
            Logger.d(TAG, "Seeded the directory from cache at version ${cached.document.directory.version}")
        }
    }

    /** The highest version this device has ever verified, from whichever source knows it. */
    private fun rollbackFloor(): Long = userPreferences.getLong(UserPreferences.KEY_DIRECTORY_MIN_VERSION, 0L)

    /** Raises the persisted floor to [version]; never lowers it. */
    private fun raiseRollbackFloor(version: Long) {
        if (version > rollbackFloor()) {
            userPreferences.saveLong(UserPreferences.KEY_DIRECTORY_MIN_VERSION, version)
        }
    }

    private companion object {
        const val TAG = "OrgDirectoryRepository"

        /** `docs/protocols/whistles.md`, "Signed directory": revalidate at most every 15 minutes unless forced. */
        const val REFRESH_THROTTLE_MS = 15L * 60L * 1000L
    }
}
