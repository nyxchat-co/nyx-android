package com.nyx.nyxchat.data.wake

import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.data.push.JcaPushKeystore
import com.nyx.nyxchat.data.storage.AndroidAtomicBytes
import com.nyx.nyxchat.data.storage.FolderAppDirs
import com.nyx.nyxchat.data.tor.FakeTorEngine
import com.nyx.nyxchat.data.tor.FakeTorNetwork
import com.nyx.nyxchat.data.tor.OnionFixtures
import com.nyx.nyxchat.data.tor.PowSolver
import com.nyx.nyxchat.data.tor.TorBridgeStore
import com.nyx.nyxchat.data.tor.TorDirectories
import com.nyx.nyxchat.data.tor.TorHttp
import com.nyx.nyxchat.data.tor.TorStatus
import com.nyx.nyxchat.data.tor.torControllerOf
import com.nyx.nyxchat.domain.notification.WakeNotifier
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.Base64

/** The closed-app pass: it starts Tor, reads the log from the cursor, notifies and stops Tor, and does nothing when no key is registered. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class WakeLogPassTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val keyBytes = ByteArray(32) { it.toByte() }
    private val key = Base64.getUrlEncoder().withoutPadding().encodeToString(keyBytes)
    private val day = 20_000L
    private val slot = WakeSlot.id(key)

    // Past the minute after midnight, before which a new day is not read
    private val now = day * 86_400_000L + 120_000L
    private val engine = FakeTorEngine()
    private val network = FakeTorNetwork()
    private val tor by lazy { torControllerOf(engine, TorDirectories.under(folder.root), OnionFixtures.hosts, network = network) }
    private val store by lazy { WakeTagStore(JcaPushKeystore(), { now }, FolderAppDirs { folder.root }, ::AndroidAtomicBytes) }
    private val notified = mutableListOf<Set<NotificationKind>>()
    private val reads = mutableListOf<Pair<Long, Long>>()
    private var pages = mapOf<Pair<Long, Long>, WakeLogPage>()
    private var readFails = false

    private val reader = object : WakeLogReader {
        override suspend fun page(day: Long, from: Long): WakeLogPage? {
            reads += day to from
            if (readFails) throw IOException("down")
            return pages[day to from]
        }
    }
    private val notifier = object : WakeNotifier {
        override fun notifyWake(kinds: Set<NotificationKind>) {
            notified += kinds
        }

        override fun canShowMessageWakes() = true

        override fun canShowRing() = true
    }
    private val bridges = TorBridgeStore(
        object : AutoDownloadPreferences {
            override fun getString(key: String): String? = null

            override fun putString(key: String, value: String) = Unit
        },
    )
    private val follower by lazy {
        WakeLogFollower(tor, bridges, WakeLogClient(TorHttp(tor, OnionFixtures.hosts), OnionFixtures.hosts, FixedPow), WakeHits(store, notifier) { now }, store) { now }
    }
    private val pass by lazy { WakeLogPass(tor, bridges, reader, WakeHits(store, notifier) { now }, store, follower) { now } }

    private object FixedPow : PowSolver {
        override suspend fun solve(nonce: ByteArray, did: String, bits: Int): Long = 0L
    }

    @Test
    fun `a follower on a phone with no level chosen neither throws nor starts Tor`() = runTest {
        val unchosen = torControllerOf(engine, TorDirectories.under(folder.root), OnionFixtures.hosts, network = network, levelChosen = false)
        val waiting = WakeLogFollower(unchosen, bridges, WakeLogClient(TorHttp(unchosen, OnionFixtures.hosts), OnionFixtures.hosts, FixedPow), WakeHits(store, notifier) { now }, store) { now }

        val job = launch { waiting.follow() }
        advanceTimeBy(60_000L)
        runCurrent()

        assertTrue(job.isActive)
        assertEquals(emptyList<String>(), engine.calls)
        job.cancelAndJoin()
    }

    @Test
    fun `with no key registered the pass starts nothing`() = runTest {
        assertTrue(pass.run())

        assertEquals(emptyList<String>(), engine.calls)
        assertEquals(emptyList<Pair<Long, Long>>(), reads)
    }

    @Test
    fun `the pass starts Tor, reads the log from the boundary below the cursor, notifies and stops Tor`() = runTest {
        store.sync(listOf(WakeKey(key)))
        store.update { it.copy(cursor = WakeCursor(day, 4098)) }
        // The two entries before the cursor were read already: only the tag after them hits
        pages = mapOf(
            (day to 4096L) to WakeLogPage(day, 4096, longArrayOf(WakeTags.tag(keyBytes, day, 5), 8L, 9L, WakeTags.tag(keyBytes, day, 5))),
            (day to 4100L) to WakeLogPage(day, 4100, longArrayOf()),
        )

        val result = async { pass.run() }
        runCurrent()
        engine.emit(TorStatus.Ready)
        advanceUntilIdle()

        assertTrue(result.await())
        assertEquals(listOf(day to 4096L, day to 4100L), reads)
        assertEquals(listOf(setOf(NotificationKind.MESSAGE)), notified)
        assertEquals(WakeCursor(day, 4100), store.read().cursor)
        assertEquals(setOf(slot), store.read().pending)
        assertEquals(TorStatus.Off, tor.status.value)
    }

    @Test
    fun `earlier days are read from their first entry, up to today`() = runTest {
        store.sync(listOf(WakeKey(key)))
        store.update { it.copy(cursor = WakeCursor(day - 1, 7)) }
        pages = mapOf(
            ((day - 1) to 0L) to WakeLogPage(day - 1, 0, longArrayOf()),
            (day to 0L) to WakeLogPage(day, 0, longArrayOf()),
        )

        val result = async { pass.run() }
        runCurrent()
        engine.emit(TorStatus.Ready)
        advanceUntilIdle()

        assertTrue(result.await())
        assertEquals(listOf((day - 1) to 0L, day to 0L), reads)
    }

    @Test
    fun `a Tor that is not ready in time ends the pass for a retry and releases Tor`() = runTest {
        store.sync(listOf(WakeKey(key)))

        val result = async { pass.run() }
        advanceUntilIdle()

        assertFalse(result.await())
        assertEquals(emptyList<Pair<Long, Long>>(), reads)
        assertEquals(emptyList<Set<NotificationKind>>(), notified)
        assertEquals(TorStatus.Off, tor.status.value)
    }

    @Test
    fun `a stall does not end the pass, the ladder gets its time`() = runTest {
        store.sync(listOf(WakeKey(key)))
        pages = mapOf((day to 0L) to WakeLogPage(day, 0, longArrayOf()))

        val result = async { pass.run() }
        runCurrent()
        engine.emit(TorStatus.Failed("blocked"))
        runCurrent()
        engine.emit(TorStatus.Bootstrapping(30))
        engine.emit(TorStatus.Ready)
        advanceUntilIdle()

        assertTrue(result.await())
    }

    @Test
    fun `a phone with no network ends the pass at once`() = runTest {
        store.sync(listOf(WakeKey(key)))
        network.onlineFlow.value = false

        val result = async { pass.run() }
        runCurrent()

        assertFalse(result.await())
        assertEquals(TorStatus.Off, tor.status.value)
    }

    @Test
    fun `a log that cannot be read ends the pass for a retry`() = runTest {
        store.sync(listOf(WakeKey(key)))
        readFails = true

        val result = async { pass.run() }
        runCurrent()
        engine.emit(TorStatus.Ready)
        advanceUntilIdle()

        assertFalse(result.await())
        assertEquals(TorStatus.Off, tor.status.value)
    }

    @Test
    fun `a page whose day or first index is not the one asked for is refused and moves nothing`() = runTest {
        store.sync(listOf(WakeKey(key)))
        pages = mapOf((day to 0L) to WakeLogPage(day, 5, longArrayOf(WakeTags.tag(keyBytes, day, 5))))

        val result = async { pass.run() }
        runCurrent()
        engine.emit(TorStatus.Ready)
        advanceUntilIdle()

        assertFalse(result.await())
        assertEquals(null, store.read().cursor)
        assertEquals(emptyList<Set<NotificationKind>>(), notified)
    }

    @Test
    fun `a stored cursor ahead of today is read past, from the start of today`() = runTest {
        store.sync(listOf(WakeKey(key)))
        store.update { it.copy(cursor = WakeCursor(day + 40, 3)) }
        pages = mapOf((day to 0L) to WakeLogPage(day, 0, longArrayOf()))

        val result = async { pass.run() }
        runCurrent()
        engine.emit(TorStatus.Ready)
        advanceUntilIdle()

        assertTrue(result.await())
        assertEquals(listOf(day to 0L), reads)
    }
}
