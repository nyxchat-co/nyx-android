package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.backup.BackupFailure
import com.nyx.nyxchat.domain.backup.BackupProgress
import com.nyx.nyxchat.domain.backup.BackupResult
import com.nyx.nyxchat.domain.backup.BackupSummary
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.backup.LinkArchive
import com.nyx.nyxchat.domain.backup.RestoreRecovery
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.transfer.WipeNotice
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyBlocking
import org.mockito.kotlin.whenever
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files

/** The new device's side of a link, against a main device that is only the frames it sends. */
@OptIn(ExperimentalCoroutinesApi::class)
class LinkJoinFlowTest {

    private class MemoryBook : DeviceBook {
        val rows = mutableMapOf<String, OwnDevice>()

        override suspend fun ownDevices() = rows.values.toList()

        override suspend fun ownDeviceById(id: String) = rows[id]

        override suspend fun ownDeviceByPeerLink(linkPeerDid: String) = rows.values.firstOrNull { it.linkPeerDid == linkPeerDid }

        override suspend fun pendingJoinOn(linkOurDid: String) = rows.values.firstOrNull { it.linkOurDid == linkOurDid && it.name.isBlank() }

        override suspend fun putOwnDevice(device: OwnDevice) {
            rows[device.id] = device
        }

        override suspend fun deleteOwnDevice(id: String) {
            rows.remove(id)
        }

        override suspend fun nameOwnDevice(id: String, name: String, platform: String): Boolean {
            val row = rows[id]?.takeIf { it.name.isEmpty() } ?: return false
            rows[id] = row.copy(name = name, platform = platform)
            return true
        }

        val owed = mutableListOf<OwnDevice>()
        var mine = emptySet<String>()

        override suspend fun isListed(ownDeviceId: String) = false

        override suspend fun owedUnlinks() = owed.toList()

        override suspend fun oweUnlink(device: OwnDevice) {
            owed += device
        }

        override suspend fun settleUnlink(device: OwnDevice) {
            owed.remove(device)
        }

        override suspend fun forgetSettings() = Unit

        override suspend fun isMain() = rows.values.none { it.main }

        override suspend fun thisDeviceRoots() = mine

        override suspend fun thisDeviceDid(root: String): String? = null

        override suspend fun putThisDevice(did: String, root: String, ik: ByteArray?, report: suspend () -> Unit) = report()

        override suspend fun putOwnList(root: String, version: Long, tag: String, blob: ByteArray) = Unit
    }

    private class RecordingArchive(var result: BackupResult<BackupSummary> = BackupResult.Success(BackupSummary(1, 1, 0, 1))) : LinkArchive {
        var key: ByteArray? = null
        var bytes: ByteArray? = null
        var hang = false

        override suspend fun createLink(output: OutputStream, key: ByteArray, progress: (BackupProgress) -> Unit) = error("A new device makes no snapshot")

        override suspend fun restoreLink(input: InputStream, key: ByteArray, progress: (BackupProgress) -> Unit): BackupResult<BackupSummary> {
            this.key = key.copyOf()
            bytes = input.readBytes()
            if (hang) awaitCancellation()
            return result
        }

        override suspend fun createHistory(output: OutputStream, key: ByteArray, progress: (BackupProgress) -> Unit) = error("A new device sends no history")

        override suspend fun restoreHistory(input: InputStream, key: ByteArray, onTaken: () -> Unit, progress: (BackupProgress) -> Unit) = error("The history is not part of the snapshot")
    }

    private val level = PrivacyLevel.TOR
    private val env: LinkEnvironment = mock {
        onBlocking { level() } doReturn level
        on { deviceName() } doReturn "Nyx on Linux"
        on { platform() } doReturn "desktop"
    }
    private val transport: LinkTransport = mock()
    private val minter: DeviceMinter = mock { onBlocking { mintAll(any()) } doReturn 1 }
    private val archive = RecordingArchive()
    private val book = MemoryBook()
    private val marker = MemoryJoinMarker()
    private val time = TestScope()
    private var slept = 0L
    private val clock = LinkClock { time.testScheduler.currentTime + slept }
    private val progress = JoinProgress(BackupWorkHold(), clock, marker, time.backgroundScope)
    private var chats = listOf(RootChat(ROOT, "chat", emptyList()))
    private var signed = true
    private val roots = object : RootChats {
        override suspend fun all() = chats

        override suspend fun isListed(root: String) = signed
    }
    private val queue: SyncQueue = mock { onBlocking { nothingOwedTo(any()) } doReturn true }
    private val users: UserRepository = mock { onBlocking { isSetupComplete() } doReturn false }
    private val recovery: RestoreRecovery = mock { on { isPending() } doReturn false }
    private val erased = mutableListOf<WipeNotice?>()
    private lateinit var confirmation: JoinConfirmation
    private lateinit var cache: File
    private lateinit var join: JoinAccountUseCase

    private fun runTest(body: suspend TestScope.() -> Unit) = time.runTest(testBody = body)

    @Before
    fun setUp() = runBlocking {
        cache = Files.createTempDirectory("nyx-join").toFile()
        whenever(env.cacheDirectory()).thenReturn(cache)
        whenever(transport.mintLinkDid()).thenReturn(LINK_DID)
        whenever(transport.mintLinkBundle(LINK_DID)).thenReturn(PeerBundle(ByteArray(32) { 1 }, ByteArray(32) { 2 }, ByteArray(PeerBundle.KEM_BYTES) { 3 }, 0))
        whenever(transport.send(any(), any(), any(), any())).thenReturn(WireResult.ACKED)
        val signer = object : ListSigner {
            override suspend fun sign(root: String, version: Long, devices: List<Pair<String, ByteArray>>) = SignedList(ByteArray(1), "tag")

            override suspend fun tag(blob: ByteArray) = "tag"
        }
        confirmation = JoinConfirmation(env, book, roots, minter, queue)
        val leaver = DeviceLeaver {
            erased += it
            marker.clear()
        }
        val unfinished = UnfinishedJoin(book, transport, queue, OwedUnlinks(book, transport), users, recovery, { leaver }, marker, mock())
        join = JoinAccountUseCase(env, transport, book, archive, minter, signer, mock(), progress, mock(), marker, confirmation, unfinished, clock, BackupWorkHold(), time.backgroundScope)
    }

    @After
    fun tearDown() {
        cache.deleteRecursively()
    }

    private suspend fun showCode(): LinkCode = checkNotNull(LinkCodec.parse(checkNotNull(join.showCode())))

    private suspend fun pair(): LinkCode = showCode().also { join.onLink(LINK_DID, MAIN_DID, LinkFrames.Link(it.nonce, "Phone")) }

    private suspend fun fileSnapshot() {
        for (chunk in SnapshotChunker.split("s1", ByteArray(10))) join.onSnapshot(chunk)
    }

    @Test
    fun `the code names the desktop, its level and the link DID the main device writes to`() = runTest {
        val code = showCode()

        assertEquals(LINK_DID, code.did)
        assertEquals(level, code.level)
        assertEquals("desktop", code.platform)
        assertEquals(JoinStep.SHOWING_CODE, progress.step.value)
        assertEquals(code.nonce, book.pendingJoinOn(LINK_DID)?.id)
    }

    @Test
    fun `the main device scans the code, sends the snapshot, and the desktop files it and mints its DIDs`() = runTest {
        val code = showCode()
        join.onLink(LINK_DID, MAIN_DID, LinkFrames.Link(code.nonce, "Phone"))

        assertEquals(JoinStep.PAIRED, progress.step.value)
        verify(transport).send(eq(LinkFrames.TYPE_ACCEPT), argThat { optString("nonce") == code.nonce && optString("platform") == "desktop" }, eq(LINK_DID), eq(MAIN_DID))
        assertEquals(MAIN_DID, book.ownDeviceById(code.nonce)?.linkPeerDid)

        val snapshot = ByteArray(300) { it.toByte() }
        for (chunk in SnapshotChunker.split("s1", snapshot, chunkBytes = 128)) join.onSnapshot(chunk)

        assertArrayEquals(LinkKeys.snapshotKey(code.nonce), archive.key)
        assertArrayEquals(snapshot, archive.bytes)
        assertEquals(JoinStep.MINTING, progress.step.value)
        assertEquals(JoinStage.FILED, marker.stage())

        confirmation.onNamed()
        runCurrent()

        assertNull(marker.stage())
        assertFalse(File(cache, "link-snapshot.part").exists())
        advanceTimeBy(2 * LinkCodec.JOIN_CONFIRM_SECONDS * 1000)
        assertEquals("no limit runs over what follows a join", JoinStep.DONE, progress.step.value)
    }

    @Test
    fun `a refusal from the main device ends the code and keeps its reason, and one for another code is dropped`() = runTest {
        val code = showCode()

        join.onRefused(LINK_DID, LinkFrames.Refused("not-this-code", LinkRefusal.LIMIT))
        assertEquals(JoinStep.SHOWING_CODE, progress.step.value)

        join.onRefused(LINK_DID, LinkFrames.Refused(code.nonce, LinkRefusal.NO_SUBSCRIPTION))

        assertEquals(JoinStep.REFUSED, progress.step.value)
        assertEquals(LinkRefusal.NO_SUBSCRIPTION, progress.refusal.value)
        assertNull(book.pendingJoinOn(LINK_DID))
        assertFalse(progress.step.value.underway)
    }

    @Test
    fun `a snapshot the archive refuses fails the join and mints nothing`() = runTest {
        val code = showCode()
        join.onLink(LINK_DID, MAIN_DID, LinkFrames.Link(code.nonce, "Phone"))
        archive.result = BackupResult.Failed(BackupFailure.Io())

        for (chunk in SnapshotChunker.split("s1", ByteArray(10))) join.onSnapshot(chunk)

        assertEquals(JoinStep.FAILED, progress.step.value)
        verifyBlocking(minter, never()) { mintAll(any()) }
    }

    @Test
    fun `at Maximum a join is complete with its first mailbox, whose report waits for the link of the pair, and the schedule makes the rest`() = runTest {
        whenever(env.level()).thenReturn(PrivacyLevel.MAXIMUM)
        val code = showCode()
        join.onLink(LINK_DID, MAIN_DID, LinkFrames.Link(code.nonce, "Phone"))

        fileSnapshot()
        advanceTimeBy(60_000L)
        assertEquals("no mailbox could be made yet", JoinStep.MINTING, progress.step.value)

        book.mine = setOf(ROOT)
        advanceTimeBy(16_000L)

        assertEquals(JoinStep.DONE, progress.step.value)
        verifyBlocking(minter, never()) { mintAll(DeviceMinter.MAX_PER_PASS) }
    }

    @Test
    fun `an import that outlasts its limit is cancelled and fails the join, and no DONE follows`() = runTest {
        pair()
        archive.hang = true

        fileSnapshot()

        assertEquals(JoinStep.FAILED, progress.step.value)
        assertEquals("the pair is still there to tell", JoinStage.PAIRED, marker.stage())
        verifyBlocking(minter, never()) { mintAll(any()) }
    }

    @Test
    fun `an import that could not take back what it filed erases the device`() = runTest {
        pair()
        archive.result = BackupResult.Failed(BackupFailure.Io())
        whenever(recovery.isPending()).thenReturn(true)

        fileSnapshot()
        advanceTimeBy(1_000)

        assertEquals(listOf<WipeNotice?>(WipeNotice.LinkUnfinished), erased)
    }

    @Test
    fun `a join nobody confirms in fifteen minutes tells the main device, erases itself and never says it is done`() = runTest {
        val code = pair()
        fileSnapshot()

        advanceTimeBy((LinkCodec.JOIN_CONFIRM_SECONDS - 1) * 1000)
        assertEquals(JoinStep.MINTING, progress.step.value)
        assertTrue(erased.isEmpty())
        advanceTimeBy(2_000)

        assertEquals(JoinStep.STARTING_OVER, progress.step.value)
        assertEquals(listOf<WipeNotice?>(WipeNotice.LinkUnfinished), erased)
        verifyBlocking(queue) { queueForPerson(eq(code.nonce), argThat { single().t == LinkItems.LEFT }) }
    }

    @Test
    fun `a list that comes after ten minutes offline still finishes the join, and every try mints again`() = runTest {
        whenever(minter.mintAll(any())).thenThrow(IllegalStateException("offline"))
        pair()
        fileSnapshot()
        advanceTimeBy(10 * 60_000L)
        verifyBlocking(minter, atLeast(30)) { mintAll(any()) }

        confirmation.onNamed()
        runCurrent()

        assertEquals(JoinStep.DONE, progress.step.value)
        assertTrue(erased.isEmpty())
    }

    @Test
    fun `an account the main device signs no list for asks for none`() = runTest {
        for (case in listOf("no chats", "only a group it left")) {
            chats = if (case == "no chats") emptyList() else listOf(RootChat(ROOT, "group", emptyList()))
            signed = false
            book.mine = setOf(ROOT)
            book.rows.clear()
            pair()

            fileSnapshot()
            advanceTimeBy(1_000)

            assertEquals(case, JoinStep.DONE, progress.step.value)
            assertNull(marker.stage())
        }
    }

    @Test
    fun `a mark that cannot be taken off the disk leaves no join that looks done`() = runTest {
        pair()
        fileSnapshot()
        marker.writable = false
        confirmation.onNamed()
        advanceTimeBy(60_000)
        assertEquals(JoinStep.MINTING, progress.step.value)

        marker.writable = true
        advanceTimeBy(10_000)

        assertEquals(JoinStep.DONE, progress.step.value)
    }

    @Test
    fun `a disk that takes no mark answers no main device`() = runTest {
        val code = showCode()
        marker.writable = false

        join.onLink(LINK_DID, MAIN_DID, LinkFrames.Link(code.nonce, "Phone"))

        assertTrue(book.rows.isEmpty())
        verify(transport, never()).send(any(), any(), any(), any())
    }

    @Test
    fun `an unlink before anything was filed asks for a new code, one after it erases the device, and one after the join is a real one`() = runTest {
        pair()
        assertTrue(join.resetBeforeDone())
        assertEquals(JoinStep.FAILED, progress.step.value)
        assertTrue(erased.isEmpty())

        pair()
        fileSnapshot()
        confirmation.onNamed()
        runCurrent()
        assertFalse(join.resetBeforeDone())

        book.rows.clear()
        pair()
        fileSnapshot()
        assertTrue(join.resetBeforeDone())
        advanceTimeBy(1_000)
        assertEquals(listOf<WipeNotice?>(WipeNotice.LinkUnfinished), erased)
        verifyBlocking(queue, never()) { queueForPerson(any(), any()) }
    }

    @Test
    fun `a snapshot that comes a chunk every two minutes for an hour is filed whole, chunks that come twice or late included`() = runTest {
        pair()
        val snapshot = ByteArray(30 * 16) { it.toByte() }
        val chunks = SnapshotChunker.split("s1", snapshot, chunkBytes = 16)
        for (chunk in chunks) {
            advanceTimeBy(2 * 60_000L)
            join.onSnapshot(chunk)
            join.onSnapshot(chunk)
            join.onSnapshot(chunks.first())
        }

        assertArrayEquals(snapshot, archive.bytes)
        assertEquals(JoinStep.MINTING, progress.step.value)
    }

    @Test
    fun `chunks that waited out an hour of sleep file nothing`() = runTest {
        pair()
        val chunks = SnapshotChunker.split("s1", ByteArray(300), chunkBytes = 128)
        join.onSnapshot(chunks.first())
        slept = 60 * 60_000L

        chunks.drop(1).forEach { join.onSnapshot(it) }

        assertEquals(JoinStep.FAILED, progress.step.value)
        assertNull(archive.bytes)
    }

    @Test
    fun `a link frame claims a code down to its last second and not after, the hours of sleep counted`() = runTest {
        val lapsed = showCode()
        slept += LinkCodec.VALIDITY_SECONDS * 1000 + 1
        join.onLink(LINK_DID, "did:peer:stranger", LinkFrames.Link(lapsed.nonce, "Phone"))

        assertNull(book.ownDeviceById(lapsed.nonce))
        verify(transport, never()).send(any(), any(), any(), any())
        assertEquals(JoinStep.IDLE, progress.step.value)

        val code = showCode()
        slept += LinkCodec.VALIDITY_SECONDS * 1000
        join.onLink(LINK_DID, MAIN_DID, LinkFrames.Link(code.nonce, "Phone"))

        assertEquals(MAIN_DID, book.ownDeviceById(code.nonce)?.linkPeerDid)
    }

    @Test
    fun `a link frame with another nonce is dropped`() = runTest {
        showCode()

        join.onLink(LINK_DID, MAIN_DID, LinkFrames.Link("0".repeat(32), "Phone"))

        assertEquals(JoinStep.SHOWING_CODE, progress.step.value)
        verify(transport, never()).send(any(), any(), any(), any())
    }

    private companion object {
        const val ROOT = "did:peer:root"
        const val LINK_DID = "did:peer:link"
        const val MAIN_DID = "did:peer:main"
    }
}
