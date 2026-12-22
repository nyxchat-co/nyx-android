package com.nyx.nyxchat.desktop.shell

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import java.awt.AWTEvent
import java.awt.Toolkit

/**
 * The idle time and the lock state of the operating system's session. macOS and Windows tell the idle time of the whole session;
 * on Linux there is no common way to ask, so the idle time is that of Nyx's own window.
 */
class SystemSession private constructor(
    val idle: IdleSource,
    val locked: () -> Boolean,
) {
    companion object {
        fun of(os: String, commands: CommandRunner = SystemCommands): SystemSession = when {
            os.startsWith("Mac") -> SystemSession(MacIdle, { macConsoleLocked(commands.run("/usr/sbin/ioreg", "-n", "Root", "-d1")) })
            os.startsWith("Windows") -> SystemSession(WindowsIdle, WindowsIdle::inputDesktopClosed)
            else -> SystemSession(WindowInputIdle(), { loginctlLocked(commands.run("loginctl", "show-session", System.getenv("XDG_SESSION_ID").orEmpty(), "-p", "LockedHint", "--value")) })
        }
    }
}

internal fun macConsoleLocked(ioreg: String?): Boolean = ioreg != null && Regex(""""IOConsoleLocked"\s*=\s*Yes""").containsMatchIn(ioreg)

internal fun loginctlLocked(reply: String?): Boolean = reply?.trim() == "yes"

private object MacIdle : IdleSource {
    private interface CoreGraphics : Library {
        fun CGEventSourceSecondsSinceLastEventType(state: Int, eventType: Int): Double
    }

    private const val COMBINED_SESSION_STATE = 0
    private const val ANY_INPUT_EVENT = -1

    private val graphics: CoreGraphics by lazy { Native.load("CoreGraphics", CoreGraphics::class.java) }

    override fun idleMillis(): Long = (graphics.CGEventSourceSecondsSinceLastEventType(COMBINED_SESSION_STATE, ANY_INPUT_EVENT) * 1000).toLong()
}

private object WindowsIdle : IdleSource {
    @Structure.FieldOrder("cbSize", "dwTime")
    class LastInputInfo : Structure() {
        @JvmField var cbSize: Int = 0

        @JvmField var dwTime: Int = 0
    }

    private interface User32 : Library {
        fun GetLastInputInfo(info: LastInputInfo): Boolean

        fun OpenInputDesktop(flags: Int, inherit: Boolean, access: Int): Pointer?

        fun CloseDesktop(desktop: Pointer): Boolean
    }

    private interface Kernel32 : Library {
        fun GetTickCount(): Int
    }

    private const val DESKTOP_SWITCHDESKTOP = 0x0100

    private val user32: User32 by lazy { Native.load("user32", User32::class.java) }
    private val kernel32: Kernel32 by lazy { Native.load("kernel32", Kernel32::class.java) }

    override fun idleMillis(): Long {
        val info = LastInputInfo().apply { cbSize = size() }
        check(user32.GetLastInputInfo(info)) { "GetLastInputInfo failed" }
        return (kernel32.GetTickCount() - info.dwTime).toLong() and 0xFFFFFFFFL
    }

    /** While the workstation is locked the input desktop is the secure one, which a process of the user cannot open. */
    fun inputDesktopClosed(): Boolean {
        val desktop = user32.OpenInputDesktop(0, false, DESKTOP_SWITCHDESKTOP) ?: return true
        user32.CloseDesktop(desktop)
        return false
    }
}

private class WindowInputIdle : IdleSource {
    @Volatile
    private var lastInput = System.nanoTime()

    init {
        Toolkit.getDefaultToolkit().addAWTEventListener(
            { lastInput = System.nanoTime() },
            AWTEvent.KEY_EVENT_MASK or AWTEvent.MOUSE_EVENT_MASK or AWTEvent.MOUSE_MOTION_EVENT_MASK or AWTEvent.MOUSE_WHEEL_EVENT_MASK,
        )
    }

    override fun idleMillis(): Long = (System.nanoTime() - lastInput) / 1_000_000
}
