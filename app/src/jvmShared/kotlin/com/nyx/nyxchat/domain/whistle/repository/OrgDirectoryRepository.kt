package com.nyx.nyxchat.domain.whistle.repository

import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.whistle.model.OrgDirectory
import com.nyx.nyxchat.domain.whistle.model.Organization
import kotlinx.coroutines.flow.Flow

/**
 * Signed organisation directory served by the mediator (`docs/protocols/whistles.md`, "Signed directory").
 *
 * Only documents whose signature verified against an embedded trust anchor ever leave this
 * repository. The whole list is always fetched — there is no server-side search.
 */
interface OrgDirectoryRepository {
    /** The last verified directory, served from cache; null until the first successful load. */
    fun observeDirectory(): Flow<OrgDirectory?>

    /**
     * Revalidates the cached directory against `GET /orgs` (ETag aware, at most every 15 minutes
     * unless [force]) and returns the current verified document.
     */
    suspend fun refresh(force: Boolean = false): Result<OrgDirectory>

    /**
     * Re-fetches and verifies a single entry (`GET /orgs/{id}`) right before a whistle is opened.
     */
    suspend fun getOrganization(id: String): Result<Organization>
}
