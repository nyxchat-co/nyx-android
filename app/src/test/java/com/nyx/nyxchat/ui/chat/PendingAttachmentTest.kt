package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.OutgoingAttachment
import org.junit.Assert.assertEquals
import org.junit.Test

/** [PendingAttachment]: what the composer lets the user do with an item, and what it sends. */
class PendingAttachmentTest {

    @Test
    fun `should open only a still photo that goes as a photo in the editor`() {
        listOf(
            "a still photo" to PendingAttachment(URI, AttachmentKind.IMAGE, AttachmentOrigin.PHOTO_PICKER) to true,
            "a photo sent as a file" to PendingAttachment(URI, AttachmentKind.IMAGE, AttachmentOrigin.PHOTO_PICKER, sendAsFile = true) to false,
            "an animated image" to PendingAttachment(URI, AttachmentKind.IMAGE, AttachmentOrigin.PHOTO_PICKER, animated = true) to false,
            "a document" to PendingAttachment(URI, AttachmentKind.FILE, AttachmentOrigin.DOCUMENT) to false,
        ).forEach { (named, editable) -> assertEquals(named.first, editable, named.second.editable) }
    }

    @Test
    fun `should send an animated image as an image and a photo sent as a file as a file`() {
        assertEquals(OutgoingAttachment(URI, AttachmentKind.IMAGE), PendingAttachment(URI, AttachmentKind.IMAGE, AttachmentOrigin.PHOTO_PICKER, animated = true).toOutgoing())
        assertEquals(OutgoingAttachment(URI, AttachmentKind.FILE, sentAsFile = true), PendingAttachment(URI, AttachmentKind.IMAGE, AttachmentOrigin.PHOTO_PICKER, animated = true, sendAsFile = true).toOutgoing())
    }

    private companion object {
        const val URI = "content://media/picker/1"
    }
}
