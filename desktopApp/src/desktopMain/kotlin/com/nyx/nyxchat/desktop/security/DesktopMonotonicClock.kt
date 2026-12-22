package com.nyx.nyxchat.desktop.security

import com.nyx.nyxchat.data.security.MonotonicClock
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Structure
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [MonotonicClock] over the OS's time since boot, sleep included, which the date and time settings
 * cannot move. Desktops keep no boot count, so [bootCount] is unknown and the lockout notices a
 * reboot by the elapsed time falling below the point the lockout started at.
 */
@Singleton
class DesktopMonotonicClock internal constructor(private val sinceBootMs: () -> Long) : MonotonicClock {
    @Inject
    constructor() : this(systemSinceBootMs())

    override fun elapsedRealtimeMs(): Long = sinceBootMs()

    override fun bootCount(): Int = MonotonicClock.UNKNOWN_BOOT_COUNT
}

private interface Kernel32 : Library {
    fun GetTickCount64(): Long
}

internal interface LibC : Library {
    fun clock_gettime(clockId: Int, time: Timespec): Int

    fun clock_gettime_nsec_np(clockId: Int): Long
}

@Structure.FieldOrder("seconds", "nanoseconds")
internal class Timespec : Structure() {
    @JvmField var seconds: Long = 0

    @JvmField var nanoseconds: Long = 0
}

private const val CLOCK_BOOTTIME = 7
private const val MAC_CLOCK_MONOTONIC = 6
private const val NANOS_PER_MS = 1_000_000L

private fun systemSinceBootMs(): () -> Long = when {
    Platform.isWindows() -> Native.load("kernel32", Kernel32::class.java).let { lib -> { lib.GetTickCount64() } }
    Platform.isMac() -> Native.load("c", LibC::class.java).let { lib -> { lib.clock_gettime_nsec_np(MAC_CLOCK_MONOTONIC) / NANOS_PER_MS } }
    else -> Native.load("c", LibC::class.java).let { lib ->
        {
            val time = Timespec()
            check(lib.clock_gettime(CLOCK_BOOTTIME, time) == 0) { "clock_gettime failed" }
            time.seconds * 1_000 + time.nanoseconds / NANOS_PER_MS
        }
    }
}
