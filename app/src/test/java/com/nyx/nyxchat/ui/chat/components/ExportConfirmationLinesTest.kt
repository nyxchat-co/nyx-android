package com.nyx.nyxchat.ui.chat.components

import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.attachment.model.ExportWarning
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * [exportConfirmationLines] (`docs/protocols/attachments.md`, "On the device"): a file asks before it goes
 * to another app with the design's sentence word for word, an OOXML or ODF document adds the
 * office line after it, and images, video and voice notes ask nothing. Every shipped language
 * carries both lines (`NotificationStringsTest`, the `attachment_` keys).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ExportConfirmationLinesTest {

    @Test
    fun `should ask the design's sentences, the office line after the other-app line`() {
        val context = RuntimeEnvironment.getApplication()

        assertEquals(emptyList<String>(), exportConfirmationLines(ExportWarning.NONE).map(context::getString))
        assertEquals(listOf(OTHER_APP), exportConfirmationLines(ExportWarning.OTHER_APP).map(context::getString))
        assertEquals(listOf(OTHER_APP, OFFICE), exportConfirmationLines(ExportWarning.OFFICE_DOCUMENT).map(context::getString))
    }

    @Test
    fun `should name the two attachment strings`() {
        assertEquals(
            listOf(R.string.attachment_export_warning_other_app, R.string.attachment_export_warning_office),
            exportConfirmationLines(ExportWarning.OFFICE_DOCUMENT),
        )
    }

    private companion object {
        const val OTHER_APP = "The other app may connect to the internet and reveal your IP address and when you opened this file."
        const val OFFICE = "Office documents often load content from the internet when they open."
    }
}
