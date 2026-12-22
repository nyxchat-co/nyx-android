package com.nyx.nyxchat.data.reminder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidReminderAlarmTest {

    private var exactAllowed = true
    private var exactRefuses = false
    private val exact = mutableListOf<Pair<String, Long>>()
    private val windows = mutableListOf<Triple<String, Long, Long>>()
    private val cancelled = mutableListOf<String>()

    private val alarm = AndroidReminderAlarm(
        canScheduleExact = { exactAllowed },
        setExact = { id, at ->
            if (exactRefuses) throw SecurityException("permission taken back")
            exact += id to at
        },
        setWindow = { id, at, length -> windows += Triple(id, at, length) },
        cancelAlarm = { cancelled += it },
    )

    @Test
    fun `should set an exact alarm while the platform allows it`() {
        alarm.arm("a", 5_000)

        assertEquals(listOf("a" to 5_000L), exact)
        assertTrue(windows.isEmpty())
    }

    @Test
    fun `should fall back to a ten minute window when exact alarms are not granted`() {
        exactAllowed = false

        alarm.arm("a", 5_000)

        assertTrue(exact.isEmpty())
        assertEquals(listOf(Triple("a", 5_000L, 600_000L)), windows)
    }

    @Test
    fun `should fall back to the window when the permission is taken back after the check`() {
        exactRefuses = true

        alarm.arm("a", 5_000)

        assertEquals(listOf(Triple("a", 5_000L, 600_000L)), windows)
    }
}
