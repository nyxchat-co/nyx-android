package com.nyx.nyxchat.domain.search.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.model.RecentContact
import com.nyx.nyxchat.domain.repository.RecentContactsRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/**
 * Use case for searching people by name or username.
 *
 * Provides people search functionality with query-based filtering.
 * Used when the search filter is set to "People".
 */
class SearchPeopleUseCase @Inject constructor(
    private val recentContactsRepository: RecentContactsRepository,
) : UseCase<SearchPeopleUseCase.Params, Flow<List<RecentContact>>> {

    /**
     * Parameters for people search.
     *
     * @property query The search query string
     */
    data class Params(
        val query: String,
    )

    /**
     * Searches for people matching the query.
     *
     * @param params Contains the search query
     * @return Flow emitting list of matching people
     */
    override suspend fun invoke(params: Params): Flow<List<RecentContact>> = recentContactsRepository.searchPeople(
        query = params.query,
        limit = 20,
    )
}
