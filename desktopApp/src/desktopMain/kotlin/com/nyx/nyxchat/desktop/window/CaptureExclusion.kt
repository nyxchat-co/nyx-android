package com.nyx.nyxchat.desktop.window

import com.nyx.nyxchat.utils.logging.Logger
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.win32.StdCallLibrary

/** Keeps the window out of screenshots, recordings and screen shares where the OS has a call for it; Linux has none. */
internal object CaptureExclusion {
    private const val TAG = "CaptureExclusion"
    private const val WDA_EXCLUDEFROMCAPTURE = 0x11
    private const val NS_WINDOW_SHARING_NONE = 0L

    private interface User32 : StdCallLibrary {
        fun SetWindowDisplayAffinity(hwnd: Pointer, affinity: Int): Boolean
    }

    private interface ObjectiveC : Library {
        fun sel_registerName(name: String): Pointer

        fun objc_msgSend(receiver: Pointer, selector: Pointer, performed: Pointer, argument: Pointer?, waitUntilDone: Boolean): Pointer?

        fun objc_msgSend(receiver: Pointer, selector: Pointer): Long
    }

    /**
     * [handle] is the native window handle of a Compose window: the HWND on Windows, the NSWindow on macOS.
     * Returns whether the window is excluded now; on macOS 14 and later it never is, because ScreenCaptureKit ignores the sharing type. AppKit only takes `setSharingType:` on the main thread, so it is
     * performed there and waited for, then read back.
     */
    fun exclude(handle: Long): Boolean {
        if (handle == 0L) return false
        val window = Pointer(handle)
        val excluded = try {
            when {
                Platform.isWindows() -> Native.load("user32", User32::class.java).SetWindowDisplayAffinity(window, WDA_EXCLUDEFROMCAPTURE)
                Platform.isMac() -> excludeOnMac(window)
                else -> false
            }
        } catch (e: LinkageError) {
            false
        } catch (e: RuntimeException) {
            Logger.w(TAG, "Capture exclusion failed: ${e.javaClass.simpleName}")
            false
        }
        if (!excluded) Logger.w(TAG, "The window is not excluded from screen capture")
        return excluded
    }

    private fun excludeOnMac(window: Pointer): Boolean {
        val objc = Native.load("objc", ObjectiveC::class.java)
        objc.objc_msgSend(
            window,
            objc.sel_registerName("performSelectorOnMainThread:withObject:waitUntilDone:"),
            objc.sel_registerName("setSharingType:"),
            null,
            true,
        )
        val sharingTypeNone = objc.objc_msgSend(window, objc.sel_registerName("sharingType")) == NS_WINDOW_SHARING_NONE
        return sharingTypeNone && ShareExposure.honoursSharingType(System.getProperty("os.version"))
    }
}
