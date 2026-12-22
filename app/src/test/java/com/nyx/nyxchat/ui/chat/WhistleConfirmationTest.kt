package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.OutgoingAttachment
import com.nyx.nyxchat.domain.attachment.model.WhistleAttachmentWarning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which warnings Send waits on in a whistle thread (`docs/protocols/attachments.md`), and how a document's
 * name choice reaches the item the use case takes.
 */
class WhistleConfirmationTest {

    @Test
    fun `should warn before the first photo only, once for several`() {
        val photos = listOf(photo(PHOTO), photo(PHOTO_2))

        assertEquals(listOf(WhistleConfirmation(WhistleAttachmentWarning.PHOTO)), whistleConfirmationsFor(photos, hasSentImage = false))
        assertEquals(emptyList<WhistleConfirmation>(), whistleConfirmationsFor(photos, hasSentImage = true))
    }

    @Test
    fun `should show a sheet per document, after the photo warning, in selection order`() {
        val items = listOf(document(DOCUMENT, "minutes.docx"), photo(PHOTO), document(DOCUMENT_2, null))

        assertEquals(
            listOf(
                WhistleConfirmation(WhistleAttachmentWarning.PHOTO),
                WhistleConfirmation(WhistleAttachmentWarning.DOCUMENT, sourceUri = DOCUMENT, displayName = "minutes.docx"),
                WhistleConfirmation(WhistleAttachmentWarning.DOCUMENT, sourceUri = DOCUMENT_2, displayName = null),
            ),
            whistleConfirmationsFor(items, hasSentImage = false),
        )
        // A photo sent before leaves the documents' sheets
        assertEquals(
            listOf(WhistleAttachmentWarning.DOCUMENT, WhistleAttachmentWarning.DOCUMENT),
            whistleConfirmationsFor(items, hasSentImage = true).map { it.warning },
        )
    }

    @Test
    fun `should start every document sheet with its name choice off`() {
        assertTrue(whistleConfirmationsFor(listOf(document(DOCUMENT, "a.pdf")), hasSentImage = true).none { it.keepOriginalName })
    }

    @Test
    fun `should carry a document's kept name to the item it sends, and nothing else's`() {
        assertEquals(
            OutgoingAttachment(DOCUMENT, AttachmentKind.FILE, keepOriginalName = true),
            document(DOCUMENT, "a.pdf").copy(keepOriginalName = true).toOutgoing(),
        )
        assertEquals(OutgoingAttachment(DOCUMENT, AttachmentKind.FILE), document(DOCUMENT, "a.pdf").toOutgoing())
        // A photo, and an animated picture made a file, never carry it
        assertFalse(photo(PHOTO).copy(keepOriginalName = true).toOutgoing().keepOriginalName)
        val animated = PendingAttachment(PHOTO, AttachmentKind.FILE, AttachmentOrigin.PHOTO_PICKER, keepOriginalName = true)
        assertEquals(OutgoingAttachment(PHOTO, AttachmentKind.FILE, sentAsFile = true), animated.toOutgoing())
    }

    @Test
    fun `should keep the document out of a confirmation's text`() {
        val text = WhistleConfirmation(WhistleAttachmentWarning.DOCUMENT, sourceUri = DOCUMENT, displayName = "secret plans.pdf").toString()

        assertFalse(text.contains(DOCUMENT))
        assertFalse(text.contains("secret"))
    }

    private fun photo(uri: String) = PendingAttachment(uri, AttachmentKind.IMAGE, AttachmentOrigin.PHOTO_PICKER)

    private fun document(uri: String, name: String?) = PendingAttachment(uri, AttachmentKind.FILE, AttachmentOrigin.DOCUMENT, displayName = name)

    private companion object {
        const val PHOTO = "content://media/picker/0/com.android.providers.media.photopicker/media/1"
        const val PHOTO_2 = "content://media/picker/0/com.android.providers.media.photopicker/media/2"
        const val DOCUMENT = "content://com.android.providers.downloads.documents/document/42"
        const val DOCUMENT_2 = "content://com.android.providers.downloads.documents/document/43"
    }
}
