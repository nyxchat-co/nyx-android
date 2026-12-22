package com.nyx.nyxchat.desktop.shell

import com.nyx.nyxchat.data.attachments.media.VoiceRecorderState
import com.nyx.nyxchat.domain.devices.JoinStep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LockWatcherTest {
    private var idle = 0L
    private var systemLocked = false
    private var open = true
    private var inCall = false
    private var limit = 60_000L
    private var failure: RuntimeException? = null
    private var joinStep = JoinStep.IDLE
    private var wall = 1_000_000L
    private var monotonic = 5_000L
    private var locks = 0

    private val watcher = LockWatcher({ idle.also { failure?.let { throw it } } }, { systemLocked }, { open }, { inCall || joinStep.underway }, { limit }, { wall }, { monotonic }, { locks++ })

    private fun tick(ms: Long = LockWatcher.POLL_MS) {
        wall += ms
        monotonic += ms
        watcher.check()
    }

    @Test
    fun `an open session locks once the person has been idle for the limit`() {
        idle = 59_999
        tick()
        assertEquals(0, locks)

        idle = 60_000
        tick()
        assertEquals(1, locks)
    }

    @Test
    fun `the operating system's own lock locks the session`() {
        systemLocked = true
        tick()

        assertEquals(1, locks)
    }

    @Test
    fun `sleep locks the session when the wall clock ran on while the monotonic one stood still`() {
        wall += 600_000
        watcher.check()

        assertEquals(1, locks)
    }

    @Test
    fun `an ordinary delay in the poll is not sleep`() {
        tick(LockWatcher.POLL_MS + 5_000)

        assertEquals(0, locks)
    }

    @Test
    fun `nothing locks during a call and the idle time counts again once it ends`() {
        inCall = true
        idle = 10 * 60_000
        systemLocked = true
        wall += 600_000
        watcher.check()
        assertEquals(0, locks)

        inCall = false
        tick()
        assertEquals(1, locks)
    }

    @Test
    fun `idle time does not lock while a link join is under way and counts again once it ends`() {
        idle = 10 * 60_000
        for (step in listOf(JoinStep.SHOWING_CODE, JoinStep.PAIRED, JoinStep.RECEIVING, JoinStep.IMPORTING, JoinStep.MINTING)) {
            joinStep = step
            tick()
        }
        assertEquals(0, locks)

        joinStep = JoinStep.DONE
        tick()
        assertEquals(1, locks)
    }

    @Test
    fun `a sleep during a call locks once the call is over, and only once`() {
        inCall = true
        wall += 600_000
        watcher.check()
        tick()
        assertEquals(0, locks)

        inCall = false
        tick()
        assertEquals(1, locks)

        tick()
        assertEquals(1, locks)
    }

    @Test
    fun `a sleep with no open session is forgotten`() {
        open = false
        wall += 600_000
        watcher.check()

        open = true
        tick()

        assertEquals(0, locks)
    }

    @Test
    fun `with no open session nothing locks`() {
        open = false
        idle = 10 * 60_000
        systemLocked = true
        wall += 600_000

        watcher.check()

        assertEquals(0, locks)
    }

    @Test
    fun `the limit is read at each check, so a new choice counts at once`() {
        idle = 120_000
        limit = 300_000
        tick()
        assertEquals(0, locks)

        limit = 60_000
        tick()
        assertEquals(1, locks)
    }

    @Test
    fun `a check that fails locks and the next check still runs`() {
        failure = IllegalStateException("no idle reading")
        tick()
        assertEquals(1, locks)

        failure = null
        idle = 0
        tick()
        assertEquals(1, locks)
    }

    @Test
    fun `a paused or ended voice note lets the lock fire, a running one holds it`() {
        assertTrue(VoiceRecorderState.Recording(1_000).holdsSession)
        assertFalse(VoiceRecorderState.Paused(1_000).holdsSession)
        assertFalse(VoiceRecorderState.Ended(1_000).holdsSession)
        assertFalse(VoiceRecorderState.Idle.holdsSession)
    }
}
