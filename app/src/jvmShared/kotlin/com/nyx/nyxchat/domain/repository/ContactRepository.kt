package com.nyx.nyxchat.domain.repository

import com.nyx.nyxchat.domain.model.Contact
import com.nyx.nyxchat.domain.model.ContactGroup

/**
 * Repository interface for contact operations.
 * Provides access to contact data for the New Contact screen.
 */
interface ContactRepository {

    /**
     * Get all contacts grouped alphabetically by first letter.
     * @return Flow of contact groups sorted alphabetically
     */
    suspend fun getAllContactsGrouped(): List<ContactGroup>

    /**
     * Search contacts by display name.
     * @param query Search query string
     * @return List of contacts matching the search query
     */
    suspend fun searchContacts(query: String): List<Contact>

    /**
     * Toggle the selection state of a contact.
     * @param contactId ID of the contact to toggle
     * @return Updated contact with new selection state
     */
    suspend fun toggleContactSelection(contactId: String): Contact

    /**
     * Get all currently selected contacts.
     * @return List of contacts that are currently selected
     */
    suspend fun getSelectedContacts(): List<Contact>

    /**
     * Clear all contact selections.
     */
    suspend fun clearSelections()

    /**
     * Record the person behind a 1:1 conversation, or refresh the record we already have.
     *
     * Called the moment a connection becomes ACTIVE, from both sides of the pairing. Idempotent:
     * accepting twice leaves exactly one row per peer.
     *
     * @param conversationId the direct conversation with this person; doubles as the contact id,
     * so opening a contact means opening the chat that already exists.
     * @param peerDid the pairwise DID this person is reachable at.
     * @param displayName the name we know them by — what the user typed for them, or the name
     * they sent with the invitation.
     */
    suspend fun upsertDirectContact(
        conversationId: String,
        peerDid: String,
        displayName: String,
    )

    /**
     * Gives the person behind [conversationId] a name of the user's own, or clears it when
     * [nickname] is blank. It stays on this phone and shows wherever the person's name does.
     */
    suspend fun setNickname(conversationId: String, nickname: String)

    /**
     * Gives the contact of the direct chat [conversationId] a picture of the user's own, the JPEG the avatar maker made of a
     * photo, or takes it away when [jpeg] is null. It is never sent to the contact. Any other chat takes none.
     */
    suspend fun setPicture(conversationId: String, jpeg: ByteArray?)
}
