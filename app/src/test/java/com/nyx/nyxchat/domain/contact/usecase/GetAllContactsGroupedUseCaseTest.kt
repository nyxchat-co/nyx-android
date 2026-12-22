package com.nyx.nyxchat.domain.contact.usecase

import com.nyx.nyxchat.domain.model.Contact
import com.nyx.nyxchat.domain.model.ContactGroup
import com.nyx.nyxchat.domain.repository.ContactRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class GetAllContactsGroupedUseCaseTest {

    private val contactRepository = mock<ContactRepository>()
    private val useCase = GetAllContactsGroupedUseCase(contactRepository)

    @Test
    fun `invoke returns alphabetically grouped contacts`() = runTest {
        // Given - Mock contacts in repository
        val expectedGroups = listOf(
            ContactGroup(
                letter = "A",
                contacts = listOf(
                    Contact(id = "1", displayName = "Alex Flores", avatarUrl = null),
                    Contact(id = "2", displayName = "Alexander Yankovich", avatarUrl = null),
                ),
            ),
            ContactGroup(
                letter = "B",
                contacts = listOf(
                    Contact(id = "3", displayName = "Boris Smith", avatarUrl = null),
                ),
            ),
        )
        whenever(contactRepository.getAllContactsGrouped()).thenReturn(expectedGroups)

        // When - Execute use case
        val result = useCase(Unit)

        // Then - Verify result and repository call
        assertEquals(expectedGroups, result)
        verify(contactRepository).getAllContactsGrouped()
    }

    @Test
    fun `invoke returns empty list when no contacts exist`() = runTest {
        // Given - Empty contact list
        whenever(contactRepository.getAllContactsGrouped()).thenReturn(emptyList())

        // When - Execute use case
        val result = useCase(Unit)

        // Then - Verify empty result
        assertEquals(emptyList<ContactGroup>(), result)
        verify(contactRepository).getAllContactsGrouped()
    }
}
