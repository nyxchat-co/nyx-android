package com.nyx.nyxchat.ui.security

import android.os.Build
import android.os.SystemClock
import android.view.KeyboardShortcutGroup
import android.view.Menu
import android.view.MotionEvent
import android.view.Window
import com.nyx.nyxchat.utils.logging.Logger

/**
 * Keeps another app's overlay from collecting taps meant for ours (tapjacking).
 *
 * Threat model
 * - Asset: what a tap does here: confirm a contact, a PIN digit, a delete, a send.
 * - Threat actor: another installed app that can draw over ours (`SYSTEM_ALERT_WINDOW`, or a toast
 *   or an accessibility overlay).
 * - Attack vector: a translucent or fully covered overlay that passes the touch through, so the
 *   user taps a control of this app while looking at something else.
 * - Severity: LOW to MEDIUM (OWASP MASVS-PLATFORM-9 / CWE-1021).
 *
 * Two controls cover every API level this app runs on, and a third says why taps stopped:
 * - `filterTouchesWhenObscured` on the window's decor view drops a touch whenever another window
 *   covers the view, from API 26 up. The decor view is the root of every touch of the window, so
 *   the setting reaches each view under it, Compose content included.
 * - From API 31, `Window.setHideOverlayWindows(true)` has the system hide the overlays of other
 *   apps while this window is shown (it needs `HIDE_OVERLAY_WINDOWS`, a normal permission).
 * - Below API 31 nothing hides a full-screen overlay that lets touches through, a blue-light or
 *   dimmer app say, and the filter then drops every tap, the PIN pad included. The window's
 *   callback sees each touch before the filter does: on a touch that starts flagged as obscured it
 *   shows [ObscuredTouchNotice] and the user knows to turn the other app off. The notice shows at
 *   most once in [NOTICE_INTERVAL_MS], so a run of taps does not stack notices.
 *
 * `MainActivity` calls [apply]: it is the one activity of the app that shows anything, the share,
 * invite and backup-reminder activities hand over and finish at once. A Compose dialog has a
 * window of its own and goes through [SecureDialogWindow].
 */
object TapjackProtection {

    /** Protects [window]; [onObscured] tells the user why taps stop. */
    fun apply(window: Window, onObscured: () -> Unit) = apply(window, onObscured, SystemClock::elapsedRealtime)

    internal fun apply(window: Window, onObscured: () -> Unit, elapsedRealtime: () -> Long) {
        window.decorView.filterTouchesWhenObscured = true
        window.callback?.let { callback ->
            // The dialog windows call this on every recomposition; one notice per window is enough
            if (callback !is ObscuredTouchNotice) {
                window.callback = ObscuredTouchNotice(callback, onObscured, elapsedRealtime)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // A build that lost the permission loses the overlay hiding only, never the screen
            try {
                window.setHideOverlayWindows(true)
            } catch (e: SecurityException) {
                Logger.w(TAG, "Overlay hiding refused (${e.javaClass.simpleName})")
            }
        }
    }

    /** The notice shows again no sooner than this after it last did. */
    internal const val NOTICE_INTERVAL_MS = 30_000L

    private const val TAG = "TapjackProtection"

    /**
     * The window's callback, which tells the user when a touch arrives flagged as obscured. The
     * decor view drops that touch after this callback has seen it; nothing else changes, every
     * call goes to [delegate], the default methods of the interface included.
     */
    private class ObscuredTouchNotice(
        private val delegate: Window.Callback,
        private val onObscured: () -> Unit,
        private val elapsedRealtime: () -> Long,
    ) : Window.Callback by delegate {
        private var lastNoticeAt: Long? = null

        override fun dispatchTouchEvent(event: MotionEvent?): Boolean {
            if (event != null &&
                event.actionMasked == MotionEvent.ACTION_DOWN &&
                event.flags and MotionEvent.FLAG_WINDOW_IS_OBSCURED != 0
            ) {
                notice()
            }
            return delegate.dispatchTouchEvent(event)
        }

        // Kotlin's delegation skips the default methods of a Java interface, so these two go on by hand
        override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>?, menu: Menu?, deviceId: Int) = delegate.onProvideKeyboardShortcuts(data, menu, deviceId)

        override fun onPointerCaptureChanged(hasCapture: Boolean) = delegate.onPointerCaptureChanged(hasCapture)

        private fun notice() {
            val now = elapsedRealtime()
            val last = lastNoticeAt
            if (last != null && now - last < NOTICE_INTERVAL_MS) return
            lastNoticeAt = now
            onObscured()
        }
    }
}
