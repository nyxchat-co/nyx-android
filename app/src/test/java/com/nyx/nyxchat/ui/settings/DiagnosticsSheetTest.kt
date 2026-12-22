package com.nyx.nyxchat.ui.settings

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.diag.model.DiagPreview
import com.nyx.nyxchat.domain.diag.model.DiagUpload
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class DiagnosticsSheetTest {
    private val tail = "It holds no names, contacts, messages or addresses."

    private fun sheet(preview: DiagPreview, upload: DiagUpload = DiagUpload.Idle) = ComposeSemanticsHost { MyApplicationTheme { DiagnosticsSheetContent(upload = upload, preview = preview, onSend = {}) } }

    private fun report(count: Int) = DiagPreview("""{"v":1}""", List(count) { "e$it" })

    @Test
    fun `summary counts the recorded errors`() {
        val expected = mapOf(
            1 to "A report of 1 recorded error from the last 7 days. $tail",
            3 to "A report of 3 recorded errors from the last 7 days. $tail",
        )
        for ((count, text) in expected) sheet(report(count)).use { assertTrue(text, it.hasText(text)) }
    }

    @Test
    fun `an empty report shows the empty text and no link`() {
        sheet(report(0)).use { host ->
            assertTrue(host.hasText("Nothing has been recorded since the log was last cleared."))
            assertFalse(host.hasText("Show what is sent"))
        }
    }

    @Test
    fun `the raw report is hidden until the link is pressed`() {
        sheet(report(2)).use { host ->
            assertFalse(host.hasText("""{"v":1}""" + "\ne0\ne1"))
            host.click(host.nodeWithText("Show what is sent"))
            host.settle()
            assertTrue(host.hasText("""{"v":1}""" + "\ne0\ne1"))
            assertTrue(host.hasText("Hide what is sent"))
            host.click(host.nodeWithText("Hide what is sent"))
            host.settle()
            assertFalse(host.hasText("""{"v":1}""" + "\ne0\ne1"))
        }
    }

    @Test
    fun `after sending the sheet shows the status and the code`() {
        sheet(report(2), DiagUpload.Sent("ABCDE-FGHIJ")).use { host ->
            assertTrue(host.hasText("Sent."))
            assertTrue(host.hasText("ABCDE-FGHIJ"))
            assertTrue(host.hasText("Give this code to Nyx support if they ask for it. With it, the report can be linked to you and deleted."))
            assertFalse(host.hasText("Show what is sent"))
        }
    }
}
