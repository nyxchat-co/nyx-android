package com.nyx.nyxchat.domain.repository

import com.nyx.nyxchat.domain.model.RecentContact
import kotlinx.coroutines.flow.Flow

/**
 * Repository interface for managing recent contacts.
 * Provides access to recently contacted users for search functionality.
 */
interface RecentContactsRepository {

    /**
     * Gets a flow of recent contacts ordered by last contacted time.
     *
     * @param limit Maximum number of recent contacts to return
     * @return Flow emitting list of recent contacts
     */
    fun getRecentContacts(limit: Int = 10): Flow<List<RecentContact>>

    /**
     * Searches for people by name or username.
     *
     * @param query Search query string
     * @param limit Maximum number of results to return
     * @return Flow emitting list of matching contacts
     */
    fun searchPeople(query: String, limit: Int = 20): Flow<List<RecentContact>>
}
