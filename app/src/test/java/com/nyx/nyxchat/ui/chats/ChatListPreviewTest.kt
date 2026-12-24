package com.nyx.nyxchat.ui.chats

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationReaction
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The chat-list preview of an attachment message (`docs/protocols/attachments.md`, "On the device"): the kind as a word when
 * there is no caption, the caption itself when there is one, and a text message left as it is.
 *
 * And who a group preview credits the message to: us, a participant, a member who left (no longer
 * a participant, still named by their member row), or a short DID tail.
 */
class ChatListPreviewTest {

    @Test
    fun `an attachment message with no caption previews as its kind`() {
        assertEquals(R.string.attachment_preview_photo, attachmentPreviewRes(message(MessageType.IMAGE, "")))
        assertEquals(R.string.attachment_preview_video, attachmentPreviewRes(message(MessageType.VIDEO, "")))
        assertEquals(R.string.attachment_preview_voice, attachmentPreviewRes(message(MessageType.AUDIO, "")))
        assertEquals(R.string.attachment_preview_file, attachmentPreviewRes(message(MessageType.FILE, "")))
    }

    @Test
    fun `a caption previews as itself`() {
        assertNull(attachmentPreviewRes(message(MessageType.IMAGE, "The second page is the one I meant.")))
    }

    @Test
    fun `a text message is left alone, blank or not`() {
        assertNull(attachmentPreviewRes(message(MessageType.TEXT, "Hello")))
        assertNull(attachmentPreviewRes(message(MessageType.TEXT, "")))
        assertNull(attachmentPreviewRes(message(MessageType.SYSTEM, "")))
    }

    @Test
    fun `whitespace alone counts as no caption`() {
        assertEquals(R.string.attachment_preview_photo, attachmentPreviewRes(message(MessageType.IMAGE, "  \n")))
    }

    @Test
    fun `a group message of ours is credited to us`() {
        assertEquals(GroupPreviewSender.You, groupPreviewSender(group(), ALICE_DID, emptyMap()))
    }

    @Test
    fun `a participant is credited by name`() {
        assertEquals(GroupPreviewSender.Named("Bob"), groupPreviewSender(group(), BOB_DID, mapOf(BOB_DID to "Old Bob")))
    }

    @Test
    fun `a member who left is credited by the name their member row keeps`() {
        assertEquals(GroupPreviewSender.Named("Carol"), groupPreviewSender(group(), CAROL_DID, mapOf(CAROL_DID to "Carol")))
    }

    @Test
    fun `a sender with no name anywhere is credited by a DID tail`() {
        assertEquals(GroupPreviewSender.Named("\u2026x7Qk2a"), groupPreviewSender(group(), CAROL_DID, emptyMap()))
        assertEquals(GroupPreviewSender.Named("\u2026x7Qk2a"), groupPreviewSender(group(), CAROL_DID, mapOf(CAROL_DID to " ")))
        assertEquals(GroupPreviewSender.Unknown, groupPreviewSender(group(), "", emptyMap()))
    }

    @Test
    fun `a reaction previews only while it is newer than the last message`() {
        val reaction = ConversationReaction(BOB_DID, "x", at = 2_000L)

        assertEquals(reaction, reaction.ifNewerThan(message(MessageType.TEXT, "Hello")))
        assertNull(reaction.ifNewerThan(message(MessageType.TEXT, "Hello").copy(timestamp = 3_000L)))
        assertNull(reaction.ifNewerThan(null))
    }

    @Test
    fun `a reaction is credited to us, to the other person of a direct chat, or to a group member`() {
        val direct = group().copy(type = ConversationType.DIRECT)

        assertEquals(GroupPreviewSender.You, reactionPreviewSender(direct, ALICE_DID, emptyMap()))
        assertEquals(GroupPreviewSender.Named("Bob"), reactionPreviewSender(direct, BOB_DID, emptyMap()))
        assertEquals(GroupPreviewSender.Named("Carol"), reactionPreviewSender(group(), CAROL_DID, mapOf(CAROL_DID to "Carol")))
    }

    @Test
    fun `a nickname replaces the name of a contact, in a direct chat and in a group, and never ours`() {
        val direct = group().copy(type = ConversationType.DIRECT, nickname = "Mum")
        val group = group().copy(memberNicknames = mapOf(BOB_DID to "Bobby", CAROL_DID to "Sis"))

        assertEquals(GroupPreviewSender.Named("Mum"), reactionPreviewSender(direct, BOB_DID, emptyMap()))
        assertEquals(GroupPreviewSender.You, reactionPreviewSender(direct, ALICE_DID, emptyMap()))
        assertEquals(GroupPreviewSender.Named("Bobby"), groupPreviewSender(group, BOB_DID, emptyMap()))
        assertEquals(GroupPreviewSender.Named("Sis"), groupPreviewSender(group, CAROL_DID, mapOf(CAROL_DID to "Carol")))
    }

    private fun group() = Conversation(
        id = "group-1",
        name = "Projekat",
        participants = listOf(participant(ALICE_DID, "Alice", isCurrentUser = true), participant(BOB_DID, "Bob")),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = ConversationType.GROUP,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )

    private fun participant(userId: String, displayName: String, isCurrentUser: Boolean = false) = Participant(
        userId = userId,
        displayName = displayName,
        avatarUrl = null,
        role = ParticipantRole.MEMBER,
        joinedAt = 0L,
        isCurrentUser = isCurrentUser,
    )

    private fun message(type: MessageType, content: String) = Message(
        id = "message-1",
        conversationId = "conversation-1",
        senderId = "did:peer:2.Ez6LSpAlice",
        content = content,
        timestamp = 1_000L,
        status = MessageStatus.DELIVERED,
        type = type,
    )

    private companion object {
        const val ALICE_DID = "did:key:zAlice"
        const val BOB_DID = "did:key:zBob"
        const val CAROL_DID = "did:key:zCarolx7Qk2a"
    }
}
