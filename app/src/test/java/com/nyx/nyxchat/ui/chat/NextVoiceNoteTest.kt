package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.domain.attachment.model.Attachment
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NextVoiceNoteTest {

    @Test
    fun `should play a run of three received notes in turn and end after the last`() {
        val list = listOf(voice("a"), voice("b"), voice("c"))

        assertEquals("b", nextVoiceNote(list, "a", OWN)?.id)
        assertEquals("c", nextVoiceNote(list, "b", OWN)?.id)
        assertNull(nextVoiceNote(list, "c", OWN))
    }

    @Test
    fun `should stop where the next message is not a voice note that plays`() {
        val table = listOf(
            "a text message" to text(),
            "a photo" to message("m", attachment("p", AttachmentKind.IMAGE)),
            "a note still to download" to voice("n", state = TransferState.REMOTE),
            "a note that is downloading" to voice("n", state = TransferState.DOWNLOADING),
            "a note that expired" to voice("n", state = TransferState.EXPIRED),
            "a note that failed the check" to voice("n", state = TransferState.CORRUPT),
            "a message with a note and a photo" to message("m", attachment("n", AttachmentKind.VOICE), attachment("p", AttachmentKind.IMAGE)),
        )

        table.forEach { (what, next) -> assertNull(what, nextVoiceNote(listOf(voice("a"), next), "a", OWN)) }
    }

    @Test
    fun `should chain into a note of any sender, ours included`() {
        val list = listOf(voice("a"), voice("b", sender = OWN, state = TransferState.UPLOADED))

        assertEquals("b", nextVoiceNote(list, "a", OWN)?.id)
    }

    @Test
    fun `should not chain after a note of ours or one the list does not hold`() {
        val list = listOf(voice("a", sender = OWN), voice("b"))

        assertNull(nextVoiceNote(list, "a", OWN))
        assertNull(nextVoiceNote(list, "draft", OWN))
    }

    private fun voice(id: String, sender: String = PEER, state: TransferState = TransferState.AVAILABLE) = message(id, attachment(id, AttachmentKind.VOICE, state), sender = sender)

    private fun text() = message("t")

    private fun message(id: String, vararg items: Attachment, sender: String = PEER) = Message(
        id = "message-$id",
        conversationId = "conversation",
        senderId = sender,
        content = "",
        timestamp = 1L,
        status = MessageStatus.DELIVERED,
        type = if (items.isEmpty()) MessageType.TEXT else MessageType.AUDIO,
        attachments = items.toList(),
    )

    private fun attachment(id: String, kind: AttachmentKind, state: TransferState = TransferState.AVAILABLE) = Attachment(
        id = id,
        index = 0,
        kind = kind,
        mediaType = if (kind == AttachmentKind.VOICE) "audio/mp4" else "image/jpeg",
        sniffedType = null,
        filename = null,
        size = 1_000,
        width = null,
        height = null,
        durationMs = 5_000,
        transferState = state,
        transferredBytes = 0,
        peerFetchState = null,
    )

    private companion object {
        const val OWN = "did:own"
        const val PEER = "did:peer"
    }
}
