package com.nyx.nyxchat.desktop.shell

import com.nyx.nyxchat.utils.logging.Logger
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary

/** Whether the person asked the system for less motion. It may run a command, so it is never called on the UI thread. */
fun interface SystemMotion {
    fun reduced(): Boolean
}

/**
 * Reduce Motion on macOS, "Animation effects" on Windows, "Animations" on GNOME. A system that cannot be asked, or that did not
 * answer, has not asked for less motion.
 */
fun systemMotion(os: String, commands: CommandRunner = SystemCommands): SystemMotion {
    val asked = when {
        os.startsWith("Mac") -> SystemMotion(MacMotion::reduced)
        os.startsWith("Windows") -> SystemMotion(WindowsMotion::reduced)
        else -> SystemMotion { gnomeAnimationsOff(commands.run("gsettings", "get", "org.gnome.desktop.interface", "enable-animations")) }
    }
    return SystemMotion {
        try {
            asked.reduced()
        } catch (e: LinkageError) {
            false
        } catch (e: RuntimeException) {
            Logger.w(TAG, "The motion setting was not read: ${e.javaClass.simpleName}")
            false
        }
    }
}

internal fun gnomeAnimationsOff(reply: String?): Boolean = reply?.trim() == "false"

private object MacMotion {
    private const val APP_KIT = "/System/Library/Frameworks/AppKit.framework/AppKit"

    private interface Classes : Library {
        fun objc_getClass(name: String): Pointer?

        fun sel_registerName(name: String): Pointer

        fun objc_msgSend(receiver: Pointer, selector: Pointer): Pointer?
    }

    /** A `BOOL` is one byte; what the rest of the register holds is not defined. */
    private interface BoolMessage : Library {
        fun objc_msgSend(receiver: Pointer, selector: Pointer): Byte
    }

    fun reduced(): Boolean {
        NativeLibrary.getInstance(APP_KIT)
        val objc = Native.load("objc", Classes::class.java)
        val workspace = checkNotNull(objc.objc_msgSend(checkNotNull(objc.objc_getClass("NSWorkspace")), objc.sel_registerName("sharedWorkspace")))
        return Native.load("objc", BoolMessage::class.java).objc_msgSend(workspace, objc.sel_registerName("accessibilityDisplayShouldReduceMotion")) != 0.toByte()
    }
}

private object WindowsMotion {
    private const val SPI_GETCLIENTAREAANIMATION = 0x1042

    private interface User32 : StdCallLibrary {
        fun SystemParametersInfoW(action: Int, param: Int, value: IntByReference, change: Int): Boolean
    }

    fun reduced(): Boolean {
        val animated = IntByReference(1)
        return Native.load("user32", User32::class.java).SystemParametersInfoW(SPI_GETCLIENTAREAANIMATION, 0, animated, 0) && animated.value == 0
    }
}

private const val TAG = "SystemMotion"
