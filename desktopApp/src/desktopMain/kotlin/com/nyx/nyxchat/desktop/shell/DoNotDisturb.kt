package com.nyx.nyxchat.desktop.shell

import com.sun.jna.Library
import com.sun.jna.Native
import java.io.File

/** What the system says about quiet; [UNKNOWN] is a system that cannot be asked, or that did not answer. */
enum class FocusState { ON, OFF, UNKNOWN }

/** What the system says about quiet right now. */
fun interface SystemFocus {
    fun state(): FocusState
}

/** Whether the person has asked the system for quiet. While it is on, Nyx posts nothing: Do Not Disturb is absolute, with no exception. */
fun interface DoNotDisturb {
    fun active(): Boolean
}

/**
 * Focus on macOS, Focus assist on Windows, Do Not Disturb on GNOME and KDE. A system whose state cannot be read, for any
 * reason, is [FocusState.UNKNOWN] and never throws, so the callers that ask on every ring keep running. [systemDoNotDisturb]
 * is true only for a state that is known to be on; what rings aloud under an unknown state is the caller's rule.
 *
 * macOS keeps the Focus in a file of the user's library that the system hides from an app without Full Disk Access, and
 * has no call that tells an app the Focus without an entitlement of its own (`INFocusStatusCenter` needs the Focus Status
 * capability, which a provisioning profile grants). Without that access the state is unknown.
 */
fun systemFocus(os: String, home: String = System.getProperty("user.home"), commands: CommandRunner = SystemCommands): SystemFocus {
    val state = when {
        os.startsWith("Mac") -> SystemFocus { macFocus(File(home, MAC_ASSERTIONS).takeIf { it.canRead() }?.readText()) }
        os.startsWith("Windows") -> SystemFocus { windowsFocus(WindowsShell.state()) }
        else -> SystemFocus { linuxFocus(commands.run("gsettings", "get", "org.gnome.desktop.notifications", "show-banners"), commands.run(*KDE_INHIBITED)) }
    }
    return SystemFocus { runCatching(state::state).getOrDefault(FocusState.UNKNOWN) }
}

fun systemDoNotDisturb(os: String, home: String = System.getProperty("user.home"), commands: CommandRunner = SystemCommands): DoNotDisturb {
    val focus = systemFocus(os, home, commands)
    return DoNotDisturb { focus.state() == FocusState.ON }
}

private const val MAC_ASSERTIONS = "Library/DoNotDisturb/DB/Assertions.json"
private val KDE_INHIBITED = arrayOf(
    "gdbus", "call", "--session", "--dest", "org.freedesktop.Notifications", "--object-path", "/org/freedesktop/Notifications",
    "--method", "org.freedesktop.DBus.Properties.Get", "org.freedesktop.Notifications", "Inhibited",
)

/** `Assertions.json` of macOS lists one record per active Focus; none is no Focus, and no file is an unknown one. */
internal fun macFocus(assertions: String?): FocusState {
    if (assertions == null) return FocusState.UNKNOWN
    val records = Regex(""""storeAssertionRecords"\s*:\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL).find(assertions)?.groupValues?.get(1)
    return if (records != null && records.isNotBlank()) FocusState.ON else FocusState.OFF
}

/** `SHQUERYUSERNOTIFICATIONSTATE`: not present, busy, a full-screen app, a presentation, or quiet time is quiet; no answer is unknown. */
internal fun windowsFocus(state: Int?): FocusState = when (state) {
    null -> FocusState.UNKNOWN
    in setOf(1, 2, 3, 4, 6) -> FocusState.ON
    else -> FocusState.OFF
}

/** Quiet when either desktop says so, not quiet when one of them answered, unknown when neither did. */
internal fun linuxFocus(gnomeReply: String?, kdeReply: String?): FocusState = when {
    gnomeBannersOff(gnomeReply) || kdeInhibited(kdeReply) -> FocusState.ON
    gnomeReply != null || kdeReply != null -> FocusState.OFF
    else -> FocusState.UNKNOWN
}

internal fun gnomeBannersOff(reply: String?): Boolean = reply?.trim() == "false"

internal fun kdeInhibited(reply: String?): Boolean = reply?.contains("true") == true

private object WindowsShell {
    private interface Shell32 : Library {
        fun SHQueryUserNotificationState(state: IntArray): Int
    }

    private val shell: Shell32? by lazy { runCatching { Native.load("shell32", Shell32::class.java) }.getOrNull() }

    fun state(): Int? {
        val out = IntArray(1)
        return if (shell?.SHQueryUserNotificationState(out) == 0) out[0] else null
    }
}
