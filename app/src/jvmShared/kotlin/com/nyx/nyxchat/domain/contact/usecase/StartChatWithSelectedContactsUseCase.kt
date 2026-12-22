package com.nyx.nyxchat.domain.contact.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.repository.ContactRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import javax.inject.Inject

/**
 * Opens the conversation behind the selected contact.
 *
 * A contact is a projection of an ACTIVE 1:1 conversation: its id *is* that conversation's id
 * (see `ContactRepository.upsertDirectContact`), and the pairwise DIDs the two devices speak over
 * were minted during pairing and live on that conversation. So there is nothing to create here —
 * either the conversation exists, or the devices were never paired and no message addressed to
 * that person could be delivered anyway.
 *
 * ## Why this never creates conversations
 * Building one from the selection would address our own participant by `User.id`
 * (`user_<timestamp>`) and the peer by the contact id. Neither is a DID, so nothing in such a
 * conversation could be packed, own-message detection would see every message as someone else's,
 * and a multi-select would produce a GROUP row with no group DID and no members, which fails on
 * every send and burns the outbox retry budget. The rows would look fine and behave like a dead chat.
 *
 * A group starts from the group member picker: `CreateGroupUseCase` mints the group DID, then
 * `SendGroupInviteUseCase` runs per member. The Contacts tab does not start one.
 */
class StartChatWithSelectedContactsUseCase @Inject constructor(
    private val contactRepository: ContactRepository,
    private val messageRepository: MessageRepository,
) : NoParamsUseCase<String> {

    override suspend fun invoke(): String {
        val selectedContacts = contactRepository.getSelectedContacts()

        if (selectedContacts.isEmpty()) {
            throw IllegalStateException("No contacts selected")
        }

        if (selectedContacts.size > 1) {
            // Refused rather than half-built: see the class doc.
            throw IllegalStateException("Group chats must be created from the group flow")
        }

        val contact = selectedContacts.first()
        val conversation = messageRepository.getConversationById(contact.id)
            ?: throw IllegalStateException("No conversation exists for this contact")

        if (conversation.status != ConversationStatus.ACTIVE) {
            throw IllegalStateException("This connection is not active yet")
        }

        contactRepository.clearSelections()
        return conversation.id
    }
}
