package com.nyx.nyxchat.domain.attachment.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** [WhistleAttachmentWarning] (`docs/protocols/attachments.md`): which warning comes before which item. */
class WhistleAttachmentWarningTest {

    @Test
    fun `should warn before the first photo only, before every document and with every voice note`() {
        assertEquals(WhistleAttachmentWarning.PHOTO, WhistleAttachmentWarning.of(AttachmentKind.IMAGE, hasSentImage = false))
        assertNull(WhistleAttachmentWarning.of(AttachmentKind.IMAGE, hasSentImage = true))
        listOf(false, true).forEach { hasSentImage ->
            assertEquals(WhistleAttachmentWarning.DOCUMENT, WhistleAttachmentWarning.of(AttachmentKind.FILE, hasSentImage))
            assertEquals(WhistleAttachmentWarning.VOICE, WhistleAttachmentWarning.of(AttachmentKind.VOICE, hasSentImage))
            assertNull(WhistleAttachmentWarning.of(AttachmentKind.VIDEO, hasSentImage))
        }
    }
}
