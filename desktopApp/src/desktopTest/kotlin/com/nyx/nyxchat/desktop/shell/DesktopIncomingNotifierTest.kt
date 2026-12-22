package com.nyx.nyxchat.desktop.shell

import com.nyx.nyxchat.domain.notification.model.NotificationKind
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DesktopIncomingNotifierTest {
    private class RecordingSink : NotificationSink {
        val shown = mutableListOf<Pair<Int, String>>()
        val cancelled = mutableListOf<Int>()

        override fun show(id: Int, text: String) {
            shown += id to text
        }

        override fun cancel(id: Int) {
            cancelled += id
        }
    }

    private val sink = RecordingSink()
    private var foreground = false
    private var quiet = false
    private var clock = 1_000L
    private var locale = Locale.ENGLISH
    private val unread = mutableListOf<Boolean>()

    private val notifier = DesktopIncomingNotifier(sink, { quiet }, { foreground }, { locale }, { clock }, { unread += it })

    @Test
    fun `a message while the window is not in front shows the fixed text and nothing else`() {
        notifier.notifyIncoming(NotificationKind.CHAT)

        assertEquals(listOf(1001 to "New message"), sink.shown)
        assertEquals(listOf(true), unread)
    }

    @Test
    fun `the text follows the language the person picked`() {
        locale = Locale.GERMAN

        notifier.notifyIncoming(NotificationKind.CONNECTION)
        notifier.notifyIncoming(NotificationKind.REACTION)

        assertEquals(listOf(1003 to "Neue Verbindung", 1005 to "Jemand hat auf deine Nachricht reagiert"), sink.shown)
    }

    @Test
    fun `a chat, a whistle and an unreadable arrival read the same under one id`() {
        listOf(NotificationKind.CHAT, NotificationKind.WHISTLE, NotificationKind.MESSAGE).forEach {
            clock += 31 * 60 * 1000
            notifier.notifyIncoming(it)
        }

        assertEquals(setOf(1001 to "New message"), sink.shown.toSet())
        assertEquals(3, sink.shown.size)
    }

    @Test
    fun `with the window in front nothing shows and nothing counts as unread`() {
        foreground = true

        notifier.notifyIncoming(NotificationKind.CHAT)

        assertEquals(emptyList(), sink.shown)
        assertEquals(emptyList(), unread)
    }

    @Test
    fun `do not disturb shows nothing`() {
        quiet = true

        NotificationKind.entries.forEach(notifier::notifyIncoming)

        assertEquals(emptyList(), sink.shown)
    }

    @Test
    fun `a notification already showing is not posted again within half an hour`() {
        notifier.notifyIncoming(NotificationKind.CHAT)
        clock += 29 * 60 * 1000
        notifier.notifyIncoming(NotificationKind.CHAT)
        assertEquals(1, sink.shown.size)

        clock += 2 * 60 * 1000
        notifier.notifyIncoming(NotificationKind.CHAT)
        assertEquals(2, sink.shown.size)
    }

    @Test
    fun `forgetting alerts lets the next arrival show at once`() {
        notifier.notifyIncoming(NotificationKind.CHAT)
        notifier.forgetAlerts()
        notifier.notifyIncoming(NotificationKind.CHAT)

        assertEquals(2, sink.shown.size)
    }

    @Test
    fun `a shared notification goes with its last unseen kind and the unread mark with the last notification`() {
        notifier.notifyIncoming(NotificationKind.CHAT)
        notifier.notifyIncoming(NotificationKind.WHISTLE)
        notifier.notifyIncoming(NotificationKind.CONNECTION)

        notifier.clearIncoming(setOf(NotificationKind.CHAT))
        assertEquals(emptyList(), sink.cancelled)
        notifier.clearIncoming(setOf(NotificationKind.WHISTLE))
        assertEquals(listOf(1001), sink.cancelled)
        assertEquals(true, unread.last())
        notifier.clearIncoming()
        assertEquals(false, unread.last())
    }

    @Test
    fun `showing since is the first post of a kind, and null once cleared`() {
        notifier.notifyIncoming(NotificationKind.CONNECTION)
        clock += 60_000
        notifier.notifyIncoming(NotificationKind.CONNECTION)
        assertEquals(1_000L, notifier.showingSince(NotificationKind.CONNECTION))

        notifier.clearIncoming(setOf(NotificationKind.CONNECTION))
        assertNull(notifier.showingSince(NotificationKind.CONNECTION))
    }
}
