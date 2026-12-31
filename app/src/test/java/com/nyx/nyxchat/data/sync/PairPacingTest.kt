package com.nyx.nyxchat.data.sync

import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.entity.MailboxEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.data.wake.WakeSlot
import com.nyx.nyxchat.data.wake.WakeState
import com.nyx.nyxchat.data.wake.WakeTagStore
import com.nyx.nyxchat.data.whistle.MailboxRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import kotlin.random.Random

class PairPacingTest {

    private class Store : AutoDownloadPreferences {
        val values = mutableMapOf<String, String>()

        override fun getString(key: String) = values[key]

        override fun putString(key: String, value: String) {
            values[key] = value
        }
    }

    private val store = Store()
    private var now = 100L * DAY
    private var lastAuthAt = 0L
    private var lastTrafficAt = 0L
    private var pending = emptySet<String>()
    private val dao: DeviceDao = mock {
        onBlocking { ownDevices() } doReturn listOf(OwnDeviceEntity("phone", "Phone", "android", main = true, linkOurDid = "did:mb:link", linkPeerDid = "did:peer:b"))
    }
    private val registry: MailboxRegistry = mock()
    private val wake: WakeTagStore = mock()
    private val outbox: SyncOutbox = mock()
    private val wakeKey = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { 1 })
    private val pacing = PairPacing(store, { dao }, { registry }, { wake }, { outbox }, Random(1)) { now }

    private suspend fun pair() {
        whenever(registry.all()).thenAnswer { listOf(MailboxEntity(did = "did:mb:link", wakeKey = wakeKey, state = "ACTIVE", lastAuthAt = lastAuthAt, lastTrafficAt = lastTrafficAt)) }
        whenever(wake.read()).thenAnswer { mock<WakeState> { on { this.pending } doReturn this@PairPacingTest.pending } }
    }

    private suspend fun due(due: Boolean) = whenever(outbox.reportDue()).thenReturn(due)

    /** [time] of an open session, in the steps the scheduler counts it in. */
    private suspend fun open(time: Long) {
        pacing.sessionStarted()
        repeat((time / STEP).toInt()) { pacing.tick(STEP) }
    }

    @Test
    fun `a pair is busy for the time asked after its authentication, and while a hit of its is pending`() = runTest {
        pair()
        lastAuthAt = now - 20 * MINUTE
        assertTrue(pacing.pairBusy(30 * MINUTE))
        assertFalse(pacing.pairBusy(10 * MINUTE))

        pending = setOf(WakeSlot.id(wakeKey))
        assertTrue(pacing.pairBusy(10 * MINUTE))

        pending = emptySet()
        lastTrafficAt = now - 5 * MINUTE
        assertTrue("a link that stayed up", pacing.pairBusy(10 * MINUTE))
        lastTrafficAt = 0
        pending = setOf(WakeSlot.id(wakeKey))

        // Held, its hit is not dialled, so the hit ties nothing
        pacing.mintWaitsForPair()
        assertFalse(pacing.pairBusy(10 * MINUTE))

        // An authentication dated ahead of a clock set back holds nothing for good
        lastAuthAt = now + DAY
        assertFalse(pacing.pairBusy(30 * MINUTE))
    }

    @Test
    fun `a mint that waits for a pair holds the app's own dials for three sessions at most`() = runTest {
        assertFalse(pacing.holdsDial())
        pacing.mintWaitsForPair()
        repeat(2) {
            pacing.sessionStarted()
            assertTrue(pacing.holdsDial())
        }

        pacing.sessionStarted()
        assertFalse(pacing.holdsDial())
    }

    @Test
    fun `after a mint the pairs are left alone for 10 to 40 minutes`() {
        pacing.mintWaitsForPair()
        pacing.beforeMint()
        now += PairPacing.QUIET_MIN_MS - 1
        assertTrue(pacing.holdsDial())

        now += PairPacing.QUIET_SPREAD_MS + 1
        assertFalse(pacing.holdsDial())
    }

    @Test
    fun `a report gets a dial of the sweep a day after the pair's authentication, or once long overdue, and not early in a session`() = runTest {
        due(true)
        lastAuthAt = now
        assertFalse(pacing.owesReport(lastAuthAt))
        assertTrue(pacing.owesReport(now - DAY))

        // Sessions too short for it count for ten minutes each: after 4 hours of them at most the wait is over
        repeat(24) { open(MINUTE) }
        assertFalse("not early in a session", pacing.owesReport(lastAuthAt))

        // The session after one that was too short makes that dial after two to three minutes
        open(2 * MINUTE - STEP)
        assertFalse(pacing.owesReport(lastAuthAt))
        repeat((MINUTE / STEP).toInt() + 1) { pacing.tick(STEP) }
        assertTrue(pacing.owesReport(lastAuthAt))
    }

    @Test
    fun `in one long session the dial is made after an hour to four of the report being overdue`() = runTest {
        due(true)
        lastAuthAt = now
        open(PairPacing.REPORT_WAIT_MIN_MS - STEP)
        assertFalse(pacing.owesReport(lastAuthAt))

        repeat((PairPacing.REPORT_WAIT_SPREAD_MS / STEP).toInt() + 1) { pacing.tick(STEP) }
        assertTrue(pacing.owesReport(lastAuthAt))
    }

    @Test
    fun `nothing is counted once no report is overdue, and a lower level ends every wait`() = runTest {
        due(true)
        open(MINUTE)
        assertTrue(store.values.getValue(PairPacing.KEY_REPORT_OVERDUE).isNotEmpty())

        due(false)
        pacing.tick(STEP)
        assertTrue(store.values[PairPacing.KEY_REPORT_OVERDUE].isNullOrEmpty())
        assertFalse(pacing.owesReport(0))

        due(true)
        open(MINUTE)
        pacing.mintWaitsForPair()
        pacing.beforeMint()
        pacing.mintWaitsForPair()
        pacing.lowered()
        assertFalse(pacing.holdsDial())
        assertTrue(store.values.values.all { it.isEmpty() })
    }

    private companion object {
        const val MINUTE = 60L * 1000
        const val DAY = 24L * 60 * MINUTE
        const val STEP = 15_000L
    }
}
