package com.nyx.nyxchat.domain.attachment.model

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The composer's attach control and mic depend on the conversation alone: available in a direct
 * chat, a group and the note to self, hidden in a closed conversation, and in a whistle thread
 * that goes by its organisation's record.
 */
class AttachmentSendAvailabilityTest {

    @Test
    fun `should be available in a direct chat, a group and the note to self`() {
        listOf(direct(), group(), Conversation.noteToSelf(id = "note-1")).forEach { conversation ->
            assertEquals(AttachmentSendAvailability.Available, AttachmentSendAvailability.of(conversation))
        }
    }

    @Test
    fun `should hide the control in a whistle thread, a closed conversation and without one`() {
        assertEquals(AttachmentSendAvailability.Hidden, AttachmentSendAvailability.of(direct().copy(type = ConversationType.WHISTLE)))
        assertEquals(AttachmentSendAvailability.Hidden, AttachmentSendAvailability.of(direct().copy(status = ConversationStatus.CLOSED)))
        assertEquals(AttachmentSendAvailability.Hidden, AttachmentSendAvailability.of(null))
    }

    @Test
    fun `should hide both controls in a whistle thread while its record is unknown, absent or lists no attachments`() {
        listOf(null, PeerAttachmentSupport.Unknown, PeerAttachmentSupport.Unsupported).forEach { support ->
            assertEquals("$support", AttachmentSendAvailability.Hidden, AttachmentSendAvailability.ofWhistle(whistle(), support))
            assertEquals("$support", AttachmentSendAvailability.Hidden, AttachmentSendAvailability.ofWhistle(whistle(), support, AttachmentSendAvailability.VOICE_KINDS))
        }
    }

    @Test
    fun `should open each whistle control only for the kinds the record receives`() {
        val images = PeerAttachmentSupport.Supported(receive = setOf(AttachmentKind.IMAGE), maxBytes = 2_097_152)
        val voice = PeerAttachmentSupport.Supported(receive = setOf(AttachmentKind.VOICE), maxBytes = 2_097_152)
        val video = PeerAttachmentSupport.Supported(receive = setOf(AttachmentKind.VIDEO), maxBytes = 2_097_152)

        assertEquals(AttachmentSendAvailability.Available, AttachmentSendAvailability.ofWhistle(whistle(), images))
        assertEquals(AttachmentSendAvailability.Hidden, AttachmentSendAvailability.ofWhistle(whistle(), images, AttachmentSendAvailability.VOICE_KINDS))
        assertEquals(AttachmentSendAvailability.Hidden, AttachmentSendAvailability.ofWhistle(whistle(), voice))
        assertEquals(AttachmentSendAvailability.Available, AttachmentSendAvailability.ofWhistle(whistle(), voice, AttachmentSendAvailability.VOICE_KINDS))
        // A record that takes only video opens nothing: a source never sends one
        assertEquals(AttachmentSendAvailability.Hidden, AttachmentSendAvailability.ofWhistle(whistle(), video))
    }

    @Test
    fun `should hide the whistle controls until the thread is active, and outside whistle threads`() {
        val all = PeerAttachmentSupport.Supported(receive = AttachmentKind.entries.toSet(), maxBytes = 2_097_152)

        assertEquals(AttachmentSendAvailability.Hidden, AttachmentSendAvailability.ofWhistle(whistle().copy(status = ConversationStatus.PENDING), all))
        assertEquals(AttachmentSendAvailability.Hidden, AttachmentSendAvailability.ofWhistle(whistle().copy(status = ConversationStatus.CLOSED), all))
        assertEquals(AttachmentSendAvailability.Hidden, AttachmentSendAvailability.ofWhistle(direct(), all))
        assertEquals(AttachmentSendAvailability.Hidden, AttachmentSendAvailability.ofWhistle(null, all))
    }

    @Test
    fun `should offer in a whistle thread each received kind a source sends, and never video`() {
        val all = PeerAttachmentSupport.Supported(receive = AttachmentKind.entries.toSet(), maxBytes = 2_097_152)
        val files = PeerAttachmentSupport.Supported(receive = setOf(AttachmentKind.FILE), maxBytes = 2_097_152)

        assertTrue(AttachmentSendAvailability.offersInWhistle(AttachmentKind.IMAGE, whistle(), all))
        assertTrue(AttachmentSendAvailability.offersInWhistle(AttachmentKind.FILE, whistle(), all))
        assertTrue(AttachmentSendAvailability.offersInWhistle(AttachmentKind.VOICE, whistle(), all))
        assertFalse(AttachmentSendAvailability.offersInWhistle(AttachmentKind.VIDEO, whistle(), all))
        assertFalse(AttachmentSendAvailability.offersInWhistle(AttachmentKind.IMAGE, whistle(), files))
        assertTrue(AttachmentSendAvailability.offersInWhistle(AttachmentKind.FILE, whistle(), files))
    }

    private fun whistle(): Conversation = direct().copy(name = "Nyx Demo Desk", type = ConversationType.WHISTLE)

    private fun direct(): Conversation = Conversation(
        id = "conversation-1",
        name = null,
        participants = listOf(
            Participant(OUR, "Current User", null, ParticipantRole.OWNER, 0L, isCurrentUser = true),
            Participant(PEER, "Alice Johnson", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
        ),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0,
        updatedAt = 0,
        type = ConversationType.DIRECT,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )

    private fun group(): Conversation = direct().copy(
        name = "Release crew",
        type = ConversationType.GROUP,
        participants = direct().participants + Participant(OTHER, "Mark Anderson", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
    )

    private companion object {
        const val OUR = "did:peer:2.Ez6LSpSelf"
        const val PEER = "did:peer:2.Ez6LSpAlice"
        const val OTHER = "did:peer:2.Ez6LSpMark"
    }
}
