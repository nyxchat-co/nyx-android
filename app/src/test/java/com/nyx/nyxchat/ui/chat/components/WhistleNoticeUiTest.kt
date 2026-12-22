package com.nyx.nyxchat.ui.chat.components

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.whistle.model.WhistleNotice
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a whistle thread says while its message waits: for Tor, or for a busy newsroom, with the retry time. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class WhistleNoticeUiTest {

    private fun banner(
        pending: Boolean = false,
        closed: Boolean = false,
        notice: WhistleNotice? = null,
        onOpenTorSettings: (() -> Unit)? = null,
        block: (ComposeSemanticsHost) -> Unit,
    ) {
        ComposeSemanticsHost {
            MyApplicationTheme {
                ChatStatusBanner(isWhistlePending = pending, isWhistleClosed = closed, isGroupLeft = false, whistleNotice = notice, onOpenTorSettings = onOpenTorSettings)
            }
        }.use(block)
    }

    @Test
    fun `should say the message waits for Tor`() = banner(notice = WhistleNotice.WaitingForTor()) { host ->
        assertTrue(host.hasText("Connecting through Tor. Your message is saved and will be sent as soon as the connection is ready."))
    }

    @Test
    fun `should say the newsroom is busy and when it is tried again`() {
        val retryAt = java.util.Calendar.getInstance().apply { set(2026, 10, 26, 14, 30, 0) }.timeInMillis
        val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(retryAt))

        banner(pending = true, notice = WhistleNotice.Busy(retryAt)) { host ->
            assertTrue(host.hasText("The organisation is busy right now. Your report is saved and will be tried again at $time."))
            assertFalse("The busy notice replaces the plain waiting text", host.hasText("Waiting for the organisation to accept. You can write again once they do."))
        }
    }

    @Test
    fun `should keep the plain waiting text for a pending whistle with no notice`() = banner(pending = true) { host ->
        assertTrue(host.hasText("Waiting for the organisation to accept. You can write again once they do."))
    }

    @Test
    fun `should say nothing of Tor for a closed whistle`() = banner(closed = true, notice = WhistleNotice.WaitingForTor(stalled = true), onOpenTorSettings = {}) { host ->
        assertFalse(host.hasText("Connecting through Tor. Your message is saved and will be sent as soon as the connection is ready."))
        assertFalse("A closed whistle sends nothing, so it has no settings to offer", host.hasText("Connection settings"))
        assertTrue(host.hasText("This whistle is closed. You can still read it, but you cannot send anything more."))
    }

    @Test
    fun `should offer no way out while the wait for Tor is young`() = banner(notice = WhistleNotice.WaitingForTor(stalled = false), onOpenTorSettings = {}) { host ->
        assertTrue(host.hasText("Connecting through Tor. Your message is saved and will be sent as soon as the connection is ready."))
        assertFalse(host.hasText("Connection settings"))
    }

    @Test
    fun `should offer Connection settings once the wait has stalled, and open the settings once`() {
        var opened = 0

        banner(notice = WhistleNotice.WaitingForTor(stalled = true), onOpenTorSettings = { opened++ }) { host ->
            assertTrue(host.hasText("Connecting through Tor. Your message is saved and will be sent as soon as the connection is ready."))

            host.click(host.nodeWithText("Connection settings"))

            assertEquals(1, opened)
        }
    }

    @Test
    fun `should offer no action where nothing can open the settings`() = banner(notice = WhistleNotice.WaitingForTor(stalled = true)) { host ->
        assertFalse(host.hasText("Connection settings"))
    }

    @Test
    fun `should offer no settings for a busy newsroom`() = banner(pending = true, notice = WhistleNotice.Busy(1_000L), onOpenTorSettings = {}) { host ->
        assertFalse(host.hasText("Connection settings"))
    }
}
