package com.nyx.nyxchat.desktop.shell

import kotlin.test.Test
import kotlin.test.assertEquals

class WindowCloseTest {
    private val events = mutableListOf<String>()

    private fun close(closeToTray: Boolean, trayInstalled: Boolean = true) = WindowClose(
        closeToTray = { closeToTray },
        trayInstalled = { trayInstalled },
        hide = { events += "hide" },
        quit = { events += "quit" },
        onFirstHide = { events += "notice" },
    )

    @Test
    fun `closing the window hides it and does not quit while the tray holds the app`() {
        close(closeToTray = true).request()

        assertEquals(listOf("hide", "notice"), events)
    }

    @Test
    fun `closing quits when the person turned the tray off or the desktop has none`() {
        close(closeToTray = false).request()
        close(closeToTray = true, trayInstalled = false).request()

        assertEquals(listOf("quit", "quit"), events)
    }
}
