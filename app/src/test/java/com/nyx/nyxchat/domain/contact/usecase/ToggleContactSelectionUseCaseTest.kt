package com.nyx.nyxchat.domain.contact.usecase

import com.nyx.nyxchat.domain.model.Contact
import com.nyx.nyxchat.domain.repository.ContactRepository
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class ToggleContactSelectionUseCaseTest {

    private val contactRepository = mock<ContactRepository>()
    private val useCase = ToggleContactSelectionUseCase(contactRepository)

    @Test
    fun `invoke toggles contact selection successfully`() = runTest {
        // Given - Contact to toggle
        val contactId = "contact_1"
        val toggledContact = Contact(
            id = contactId,
            displayName = "Alex Flores",
            avatarUrl = null,
            isSelected = true,
        )
        whenever(contactRepository.toggleContactSelection(contactId)).thenReturn(toggledContact)

        // When - Execute use case
        val result = useCase(contactId)

        // Then - Verify result and repository call
        assertEquals(toggledContact, result)
        verify(contactRepository).toggleContactSelection(contactId)
    }

    @Test
    fun `invoke handles invalid contact id`() = runTest {
        // Given - Invalid contact id
        val invalidContactId = "invalid_id"
        whenever(contactRepository.toggleContactSelection(invalidContactId))
            .thenThrow(IllegalArgumentException("Contact not found: $invalidContactId"))

        // When & Then - Execute use case and verify exception
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { useCase(invalidContactId) }
        }
        verify(contactRepository).toggleContactSelection(invalidContactId)
    }
}
