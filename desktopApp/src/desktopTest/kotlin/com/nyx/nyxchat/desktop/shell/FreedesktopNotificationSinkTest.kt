package com.nyx.nyxchat.desktop.shell

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FreedesktopNotificationSinkTest {
    private val calls = mutableListOf<List<String>>()
    private var reply: String? = "(uint32 17,)\n"
    private val sink = FreedesktopNotificationSink { command ->
        calls += command.toList()
        reply
    }

    @Test
    fun `a notification is a Notify call with the text as a quoted string`() {
        sink.show(1001, "New message")

        val args = calls.single().dropWhile { it != "org.freedesktop.Notifications.Notify" }
        assertEquals(listOf("org.freedesktop.Notifications.Notify", "'Nyx'", "uint32 0", "''", "'Nyx'", "'New message'", "[]", "{}", "int32 -1"), args)
    }

    @Test
    fun `an apostrophe or backslash in the text cannot leave its quotes`() {
        sink.show(1, """it's \ ok""")

        assertTrue("""'it\'s \\ ok'""" in calls.single())
    }

    @Test
    fun `showing again under the same id replaces what the server returned`() {
        sink.show(1001, "New message")
        reply = "(uint32 18,)\n"
        sink.show(1001, "New message")

        assertEquals("uint32 17", calls[1][calls[1].indexOf("'Nyx'") + 1])
    }

    @Test
    fun `cancel closes the server's notification once`() {
        sink.show(1001, "New message")
        sink.cancel(1001)
        sink.cancel(1001)

        assertEquals(2, calls.size)
        assertEquals(listOf("org.freedesktop.Notifications.CloseNotification", "uint32 17"), calls[1].takeLast(2))
    }

    @Test
    fun `a server that does not answer leaves nothing to close`() {
        reply = null
        sink.show(1001, "New message")
        sink.cancel(1001)

        assertEquals(1, calls.size)
    }
}
