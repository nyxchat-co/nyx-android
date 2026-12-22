package com.nyx.nyxchat.domain.search.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.model.RecentContact
import com.nyx.nyxchat.domain.repository.RecentContactsRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/**
 * Use case for retrieving recent contacts for search functionality.
 *
 * Returns a flow of recent contacts ordered by last contacted time.
 * This is used in the search screen to show recently contacted users.
 */
class GetRecentContactsUseCase @Inject constructor(
    private val recentContactsRepository: RecentContactsRepository,
) : NoParamsUseCase<Flow<List<RecentContact>>> {

    /**
     * Gets recent contacts for search display.
     *
     * @return Flow emitting list of recent contacts (max 10)
     */
    override suspend fun invoke(): Flow<List<RecentContact>> = recentContactsRepository.getRecentContacts(limit = 10)
}
