package com.nyx.nyxchat.domain.call

/** What the desktop can share: a whole screen or one window, by the id the call library names it with. */
class ScreenTarget(val id: String, val title: String, val isScreen: Boolean) {
    // A window title names what the person is doing
    override fun toString(): String = "ScreenTarget(isScreen=$isScreen)"
}

/** The answer to "what can I share": the screens and windows, or why there are none. */
sealed interface ScreenSources {
    class Found(val screens: List<ScreenTarget>, val windows: List<ScreenTarget>) : ScreenSources

    /** The system refuses screen recording to Nyx until the person allows it. */
    data object PermissionDenied : ScreenSources

    data object Failed : ScreenSources
}
