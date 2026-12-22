package com.nyx.nyxchat.desktop.window

/** What Nyx does about its own window when the person shares or reads a view-once item, per system. */
internal object ShareExposure {
    private const val FIRST_MAC_IGNORING_SHARING_TYPE = 14

    /**
     * Whether the Nyx window must leave the screen before a whole screen is shared. A shared window shows only itself.
     * - Windows: `WDA_EXCLUDEFROMCAPTURE` on every Nyx window keeps it out of a whole screen from Windows 10 2004; an older build
     *   refuses the call, [windowExcluded] is then false and the window hides.
     * - macOS and Linux: nothing keeps a window out of a whole-screen capture, so the window hides.
     */
    fun hidesWindow(screen: Boolean, os: String, windowExcluded: Boolean): Boolean = screen && !(os.startsWith("Windows") && windowExcluded)

    /**
     * Whether the window's sharing type keeps it out of captures on this macOS: ScreenCaptureKit ignores it from macOS 14. An unreadable
     * version counts as ignoring it.
     */
    fun honoursSharingType(osVersion: String): Boolean =
        osVersion.substringBefore('.').toIntOrNull()?.let { it < FIRST_MAC_IGNORING_SHARING_TYPE } == true

    /** The command that opens the page where screen recording is allowed, or null on a system with no such permission. */
    fun permissionSettingsCommand(os: String): List<String>? =
        if (os.startsWith("Mac")) listOf("open", "x-apple.systempreferences:com.apple.preference.security?Privacy_ScreenCapture") else null
}
