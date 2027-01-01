package com.nyx.nyxchat.domain.security

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The presence check's enforcer over fake ports: when it erases, in which order, and what it leaves alone. */
class PresenceCheckTest {
    private val hour = 3_600_000L
    private val day = 24 * hour
    private val interval = 7 * day

    /** What happened, in order, across the ports. */
    private val events = mutableListOf<String>()

    private var stored: PresenceState? = null
    private var now = PresenceNow(elapsedMs = 0, boot = 5, wallMs = 1_000_000)
    private var armedAt: Long? = null
    private var lazyBuilds = 0
    private var sessionLocks = 0

    private val store = object : PresenceStateStore {
        override fun current() = stored

        override fun save(state: PresenceState, durable: Boolean): Boolean {
            stored = state
            return true
        }
    }
    private val clock = object : PresenceClock {
        override fun now() = now
    }
    private val alarm = object : PresenceAlarm {
        override fun arm(triggerAtElapsedMs: Long) {
            armedAt = triggerAtElapsedMs
        }

        override fun cancel() {
            armedAt = null
        }
    }
    private val reminder = object : PresenceReminder {
        override fun post() {
            events += "remind"
        }

        override fun cancel() {
            events += "reminder-cancel"
        }
    }

    private var destroyFailures = 0
    private var duressFailures = 0

    private val check = PresenceCheck(
        store = store,
        clock = clock,
        alarm = alarm,
        reminder = reminder,
        vault = dagger.Lazy {
            lazyBuilds++
            object : VaultDestroyer {
                override suspend fun destroy() {
                    if (destroyFailures > 0) {
                        destroyFailures--
                        throw IllegalStateException("keystore refused")
                    }
                    events += "destroy"
                }
            }
        },
        duress = dagger.Lazy {
            lazyBuilds++
            object : DuressResponse {
                override suspend fun run() {
                    if (duressFailures > 0) {
                        duressFailures--
                        throw IllegalStateException("wipe failed")
                    }
                    events += "erase"
                }
            }
        },
        sessionLock = dagger.Lazy {
            lazyBuilds++
            object : SessionLock {
                override fun lockNow() {
                    sessionLocks++
                }
            }
        },
        scope = CoroutineScope(Dispatchers.Unconfined),
    )

    private fun counting(usedBefore: Long, enabled: Boolean = true, reminded: Int = 0) {
        stored = PresenceState(enabled, interval, usedBefore, anchorElapsedMs = 0, anchorBoot = 5, anchorWallMs = 1_000_000, remindedStage = reminded)
    }

    /** The phone has run [ms] more since the anchor, in the same boot. */
    private fun runFor(ms: Long) {
        now = now.copy(elapsedMs = ms, wallMs = 1_000_000 + ms)
    }

    @Test
    fun `a check that is off builds nothing, arms nothing and reminds nobody`() {
        counting(usedBefore = interval, enabled = false)

        check.checkAtStart()
        runBlocking { check.onTick() }
        check.onForeground()

        assertEquals(0, lazyBuilds)
        assertEquals(emptyList<String>(), events)
        assertNull(armedAt)
    }

    @Test
    fun `a check never turned on builds nothing`() {
        stored = null

        check.checkAtStart()
        assertFalse(runBlocking { check.confirm() })

        assertEquals(0, lazyBuilds)
    }

    @Test
    fun `due at start destroys the vault before the duress erase runs`() {
        counting(usedBefore = 0)
        runFor(interval)

        check.checkAtStart()

        assertEquals(listOf("destroy", "erase"), events)
    }

    @Test
    fun `due at the alarm waits for the erase`() {
        counting(usedBefore = interval - hour)
        runFor(2 * hour)

        runBlocking { check.onTick() }

        assertEquals(listOf("destroy", "erase"), events)
    }

    @Test
    fun `a confirmation before the deadline starts the count over, re-arms and cancels the reminder`() {
        counting(usedBefore = interval - 2 * hour)
        runFor(30 * 60_000L)

        val erased = runBlocking { check.confirm() }

        assertFalse(erased)
        assertEquals(0, stored!!.usedMs)
        assertEquals(0, stored!!.remindedStage)
        assertEquals(30 * 60_000L, stored!!.anchorElapsedMs)
        assertEquals(listOf("reminder-cancel"), events)
        assertEquals(30 * 60_000L + PresencePolicy.MAX_TICK_MS, armedAt)
    }

    @Test
    fun `a confirmation after the deadline erases and does not reset the count`() {
        counting(usedBefore = interval - hour)
        runFor(2 * hour)

        val erased = runBlocking { check.confirm() }

        assertTrue(erased)
        assertEquals(listOf("destroy", "erase"), events)
        assertEquals("the count was not reset", interval - hour, stored!!.usedMs)
    }

    @Test
    fun `each reminder stage posts one notification, however often the check runs`() {
        counting(usedBefore = 0)
        val posts = mutableListOf<Int>()

        listOf(interval - 2 * day, interval - day + 1, interval - day + 2, interval - 5 * hour, interval - 5 * hour + 1, interval - 30 * 60_000L).forEach { used ->
            events.clear()
            runFor(used)
            runBlocking { check.onTick() }
            posts += events.count { it == "remind" }
        }

        assertEquals(listOf(0, 1, 0, 1, 0, 1), posts)
    }

    @Test
    fun `after a restart past the deadline the reminders come one at a time with running time`() {
        counting(usedBefore = 0)
        val posts = mutableListOf<Int>()

        listOf(0L, 0L, day - 6 * hour, day - hour, day - 1).forEach { ran ->
            events.clear()
            now = PresenceNow(elapsedMs = 60_000 + ran, boot = 6, wallMs = 1_000_000 + 10 * interval + ran)
            runBlocking { check.onTick() }
            posts += events.count { it == "remind" }
            assertFalse(check.isErasing)
        }

        assertEquals(listOf(1, 0, 1, 1, 0), posts)
    }

    @Test
    fun `the first look after a restart posts a reminder that is out again, once`() {
        listOf(
            Triple(interval - 2 * day, 0, 0),
            Triple(interval - day, 1, 1),
            Triple(interval - 30 * 60_000L, 3, 1),
        ).forEach { (used, reminded, posts) ->
            counting(usedBefore = used, reminded = reminded)
            events.clear()
            now = PresenceNow(elapsedMs = 60_000, boot = 6, wallMs = 1_000_000 + 60_000)

            repeat(2) { runBlocking { check.onTick() } }

            assertEquals("used $used", posts, events.count { it == "remind" })
        }
    }

    @Test
    fun `an open session is locked once the first reminder is out, and not before`() {
        counting(usedBefore = 0)
        runFor(interval - 2 * day)
        check.onForeground()
        assertEquals(0, sessionLocks)

        runFor(interval - day + hour)
        check.onForeground()
        assertEquals(1, sessionLocks)
    }

    @Test
    fun `turning it on counts as a confirmation and arms the alarm, turning it off cancels it`() {
        now = PresenceNow(elapsedMs = 777, boot = 9, wallMs = 5_000_000)

        check.configure(enabled = true, interval = PresenceInterval.DAYS_3)

        assertEquals(PresenceState(true, 3 * day, 0, 777, 9, 5_000_000, 0), stored)
        assertEquals(777 + PresencePolicy.MAX_TICK_MS, armedAt)

        check.configure(enabled = false, interval = PresenceInterval.DAYS_3)

        assertFalse(stored!!.enabled)
        assertNull(armedAt)
    }

    @Test
    fun `the status says when the deadline falls on the wall clock`() {
        counting(usedBefore = day)
        runFor(hour)

        val status = check.status()!!

        assertEquals(PresenceInterval.DAYS_7, status.interval)
        assertEquals(now.wallMs + interval - day - hour, status.deadlineWallMs)
    }

    @Test
    fun `due at start then a foreground and a tick destroy and erase exactly once`() {
        counting(usedBefore = 0)
        runFor(interval)

        check.checkAtStart()
        check.onForeground()
        runBlocking { check.onTick() }
        val confirmed = runBlocking { check.confirm() }

        assertEquals(listOf("destroy", "erase"), events)
        assertTrue(check.isErasing)
        assertTrue("an unlock during the erase is a failed one", confirmed)
    }

    @Test
    fun `a check that is not due is not erasing`() {
        counting(usedBefore = 0)
        runFor(hour)

        check.checkAtStart()

        assertFalse(check.isErasing)
    }

    @Test
    fun `a confirmation retries a write that failed once and keeps the reminder when both fail`() {
        counting(usedBefore = interval - 2 * hour)
        runFor(30 * 60_000L)
        var writes = 0
        var results = mutableListOf(false, true)
        val flaky = object : PresenceStateStore {
            override fun current() = stored

            override fun save(state: PresenceState, durable: Boolean): Boolean {
                writes++
                stored = state
                return if (durable) results.removeAt(0) else true
            }
        }
        val flakyCheck = PresenceCheck(flaky, clock, alarm, reminder, dagger.Lazy { error("no vault") }, dagger.Lazy { error("no erase") }, dagger.Lazy { error("no lock") }, CoroutineScope(Dispatchers.Unconfined))

        assertFalse(runBlocking { flakyCheck.confirm() })
        assertEquals(2, writes)
        assertEquals(listOf("reminder-cancel"), events)

        events.clear()
        results = mutableListOf(false, false)
        val notCounted = mutableListOf<Unit>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch { flakyCheck.unlockNotCounted.collect { notCounted += it } }
        assertFalse(runBlocking { flakyCheck.confirm() })
        collector.cancel()
        assertEquals(emptyList<String>(), events)
        assertEquals("the unlock that no write took is reported", 1, notCounted.size)
    }

    @Test
    fun `a failed vault destroy at start clears the flag, keeps the state and the next look retries`() {
        counting(usedBefore = 0)
        runFor(interval)
        destroyFailures = 1

        check.checkAtStart()

        assertFalse(check.isErasing)
        assertTrue(stored!!.enabled)
        assertTrue(events.isEmpty())

        check.checkAtStart()

        assertEquals(listOf("destroy", "erase"), events)
        assertTrue(check.isErasing)
    }

    @Test
    fun `a failed duress erase at the alarm clears the flag and the next tick retries`() {
        counting(usedBefore = 0)
        runFor(interval)
        duressFailures = 1

        runBlocking { check.onTick() }

        assertFalse(check.isErasing)
        assertTrue(stored!!.enabled)

        runBlocking { check.onTick() }

        assertEquals(listOf("destroy", "destroy", "erase"), events)
        assertTrue(check.isErasing)
    }
}
