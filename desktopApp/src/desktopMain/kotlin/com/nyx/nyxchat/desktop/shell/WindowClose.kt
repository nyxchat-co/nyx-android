package com.nyx.nyxchat.desktop.shell

/** What closing the window does: it hides while the tray can bring it back, and the app quits otherwise. */
class WindowClose(
    private val closeToTray: () -> Boolean,
    private val trayInstalled: () -> Boolean,
    private val hide: () -> Unit,
    private val quit: () -> Unit,
    private val onFirstHide: () -> Unit,
) {
    fun request() {
        if (closeToTray() && trayInstalled()) {
            hide()
            onFirstHide()
        } else {
            quit()
        }
    }
}
