package com.nyx.nyxchat.ui.chat.report

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportMailTest {

    private fun mail(subject: String, body: String) = "mailto:report@nyxchat.co?subject=$subject&body=$body"

    @Test
    fun `should carry the reason and the text and nothing else`() {
        val cases = listOf(
            Triple(ReportReason.SPAM, "", mail("Report%3A%20Spam", "Reason%3A%20Spam")),
            Triple(ReportReason.ILLEGAL, "  \n ", mail("Report%3A%20Illegal%20content", "Reason%3A%20Illegal%20content")),
            Triple(
                ReportReason.OTHER,
                "a & b #1\nline 2 \uD83D\uDE00",
                mail(
                    "Report%3A%20Something%20else",
                    "Reason%3A%20Something%20else%0D%0A%0D%0Aa%20%26%20b%20%231%0D%0Aline%202%20%F0%9F%98%80",
                ),
            ),
            Triple(
                ReportReason.THREATS,
                "\u05E9\u05DC\u05D5\u05DD",
                mail("Report%3A%20Threats%20or%20harassment", "Reason%3A%20Threats%20or%20harassment%0D%0A%0D%0A%D7%A9%D7%9C%D7%95%D7%9D"),
            ),
        )
        cases.forEach { (reason, text, expected) -> assertEquals(expected, ReportMail.link(reason, text)) }
    }

    @Test
    fun `should cut the text at the limit without splitting an emoji`() {
        val text = "a".repeat(ReportMail.MAX_TEXT - 1) + "\uD83D\uDE00"
        assertEquals(ReportMail.MAX_TEXT - 1, ReportMail.clamp(text).length)
        assertEquals(ReportMail.MAX_TEXT, ReportMail.clamp("a".repeat(ReportMail.MAX_TEXT + 5)).length)
    }

    @Test
    fun `should block after the mail app opened when the switch is on`() {
        val events = mutableListOf<String>()
        val opened = ReportMail.submit(ReportReason.SPAM, "", alsoBlock = true, open = {
            events += "open"
            true
        }, block = { events += "block" })
        assertTrue(opened)
        assertEquals(listOf("open", "block"), events)
    }

    @Test
    fun `should still block when no mail app opens`() {
        var blocked = false
        val opened = ReportMail.submit(ReportReason.SPAM, "", alsoBlock = true, open = { false }, block = { blocked = true })
        assertFalse(opened)
        assertTrue(blocked)
    }

    @Test
    fun `should not block when the switch is off`() {
        var blocked = false
        ReportMail.submit(ReportReason.SPAM, "", alsoBlock = false, open = { true }, block = { blocked = true })
        assertFalse(blocked)
    }
}
