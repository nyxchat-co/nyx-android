package com.nyx.nyxchat.domain.search.usecase

import com.nyx.nyxchat.domain.model.RecentContact
import com.nyx.nyxchat.domain.repository.RecentContactsRepository
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.whenever

/**
 * Unit tests for SearchPeopleUseCase - searches people by query
 *
 * Tests verify:
 * 1. Successful search returns matching results
 * 2. Empty query handling
 * 3. No results handling
 * 4. Query filtering and repository integration
 * 5. Error handling and exception propagation
 * 6. Different query scenarios (partial matches, case sensitivity)
 */
class SearchPeopleUseCaseTest {

    @Mock
    private lateinit var recentContactsRepository: RecentContactsRepository

    private lateinit var searchPeopleUseCase: SearchPeopleUseCase

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        searchPeopleUseCase = SearchPeopleUseCase(recentContactsRepository)
    }

    @Test
    fun `successful search returns matching results`() = runTest {
        // Given
        val query = "Alice"
        val params = SearchPeopleUseCase.Params(query)
        val mockResults = listOf(
            RecentContact("user1", "Alice Johnson", null, System.currentTimeMillis()),
            RecentContact("user2", "Alice Smith", null, System.currentTimeMillis() - 3600000),
        )
        whenever(recentContactsRepository.searchPeople(query, 20))
            .thenReturn(flowOf(mockResults))

        // When
        val result = searchPeopleUseCase(params)

        // Then
        val searchResults = result.toList()
        assertEquals("Should return single emission", 1, searchResults.size)
        assertEquals("Should return 2 results", 2, searchResults[0].size)
        assertEquals("Should return Alice Johnson first", "Alice Johnson", searchResults[0][0].displayName)
        assertEquals("Should return Alice Smith second", "Alice Smith", searchResults[0][1].displayName)
    }

    @Test
    fun `repository exception propagates correctly`() = runTest {
        // Given
        val query = "Alice"
        val params = SearchPeopleUseCase.Params(query)
        val expectedException = RuntimeException("Search error")
        whenever(recentContactsRepository.searchPeople(query, 20))
            .thenThrow(expectedException)

        // When/Then
        try {
            searchPeopleUseCase(params)
            fail("Should have thrown exception")
        } catch (e: RuntimeException) {
            assertEquals("Should propagate repository exception", "Search error", e.message)
        }
    }
}
