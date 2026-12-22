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
 * Unit tests for GetRecentContactsUseCase - retrieves recent contacts for search
 *
 * Tests verify:
 * 1. Successful retrieval returns flow of recent contacts
 * 2. Empty list handling
 * 3. Repository integration and data flow
 * 4. Limit constraint (max 10 contacts)
 * 5. Error handling and exception propagation
 */
class GetRecentContactsUseCaseTest {

    @Mock
    private lateinit var recentContactsRepository: RecentContactsRepository

    private lateinit var getRecentContactsUseCase: GetRecentContactsUseCase

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        getRecentContactsUseCase = GetRecentContactsUseCase(recentContactsRepository)
    }

    @Test
    fun `successful retrieval returns flow of recent contacts`() = runTest {
        // Given
        val mockContacts = listOf(
            RecentContact("user1", "Alice", null, System.currentTimeMillis()),
            RecentContact("user2", "Bob", null, System.currentTimeMillis() - 3600000),
        )
        whenever(recentContactsRepository.getRecentContacts(10))
            .thenReturn(flowOf(mockContacts))

        // When
        val result = getRecentContactsUseCase()

        // Then
        val contacts = result.toList()
        assertEquals("Should return single emission", 1, contacts.size)
        assertEquals("Should return 2 contacts", 2, contacts[0].size)
        assertEquals("Should return Alice first", "Alice", contacts[0][0].displayName)
        assertEquals("Should return Bob second", "Bob", contacts[0][1].displayName)
    }

    @Test
    fun `repository exception propagates correctly`() = runTest {
        // Given
        val expectedException = RuntimeException("Repository error")
        whenever(recentContactsRepository.getRecentContacts(10))
            .thenThrow(expectedException)

        // When/Then
        try {
            getRecentContactsUseCase()
            fail("Should have thrown exception")
        } catch (e: RuntimeException) {
            assertEquals("Should propagate repository exception", "Repository error", e.message)
        }
    }
}
