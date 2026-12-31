package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.backup.BackupFailure
import com.nyx.nyxchat.domain.backup.BackupProgress
import com.nyx.nyxchat.domain.backup.BackupResult
import com.nyx.nyxchat.domain.backup.BackupSummary
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.backup.LinkArchive
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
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

        override suspend fun owedUnlinks() = emptyList<OwnDevice>()

        override suspend fun oweUnlink(device: OwnDevice) = Unit

        override suspend fun settleUnlink(id: String) = Unit

        override suspend fun isMain() = rows.values.none { it.main }

        override suspend fun thisDeviceRoots() = emptySet<String>()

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
    private val minter: DeviceMinter = mock()
    private val archive = RecordingArchive()
    private val book = MemoryBook()
    private val history: HistoryArrival = mock()
    private val progress = JoinProgress(BackupWorkHold(), CoroutineScope(Dispatchers.Unconfined))
    private lateinit var cache: File
    private lateinit var join: JoinAccountUseCase

    @Before
    fun setUp() = runTest {
        cache = Files.createTempDirectory("nyx-join").toFile()
        whenever(env.cacheDirectory()).thenReturn(cache)
        whenever(transport.mintLinkDid()).thenReturn(LINK_DID)
        whenever(transport.mintLinkBundle(LINK_DID)).thenReturn(PeerBundle(ByteArray(32) { 1 }, ByteArray(32) { 2 }, ByteArray(PeerBundle.KEM_BYTES) { 3 }, 0))
        whenever(transport.send(any(), any(), any(), any())).thenReturn(WireResult.ACKED)
        val signer = object : ListSigner {
            override suspend fun sign(root: String, version: Long, devices: List<Pair<String, ByteArray>>) = SignedList(ByteArray(1), "tag")

            override suspend fun tag(blob: ByteArray) = "tag"
        }
        join = JoinAccountUseCase(env, transport, book, archive, minter, signer, mock(), progress, mock(), history)
    }

    @After
    fun tearDown() {
        cache.deleteRecursively()
    }

    private suspend fun showCode(): LinkCode = checkNotNull(LinkCodec.parse(checkNotNull(join.showCode())))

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
        verify(history).owe()
        assertEquals(JoinStep.DONE, progress.step.value)
        assertFalse(File(cache, "link-snapshot.part").exists())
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
    fun `a Maximum device mints one mailbox for the most recent chat at once and leaves the rest to the schedule`() = runTest {
        whenever(env.level()).thenReturn(PrivacyLevel.MAXIMUM)
        val code = showCode()
        join.onLink(LINK_DID, MAIN_DID, LinkFrames.Link(code.nonce, "Phone"))

        for (chunk in SnapshotChunker.split("s1", ByteArray(10))) join.onSnapshot(chunk)

        verifyBlocking(minter) { mintAll(1) }
    }

    @Test
    fun `an import that outlasts its limit is cancelled and fails the join, and no DONE follows`() = runTest {
        val code = showCode()
        join.onLink(LINK_DID, MAIN_DID, LinkFrames.Link(code.nonce, "Phone"))
        archive.hang = true

        for (chunk in SnapshotChunker.split("s1", ByteArray(10))) join.onSnapshot(chunk)

        assertEquals(JoinStep.FAILED, progress.step.value)
        verifyBlocking(minter, never()) { mintAll(any()) }
    }

    @Test
    fun `a link frame after 600 seconds claims nothing and the waiting row goes`() = runTest {
        val code = showCode()
        join.clock = { join.codeShownAt!! + LinkCodec.VALIDITY_SECONDS * 1000 + 1 }

        join.onLink(LINK_DID, "did:peer:stranger", LinkFrames.Link(code.nonce, "Phone"))

        assertNull(book.ownDeviceById(code.nonce))
        verify(transport, never()).send(any(), any(), any(), any())
        assertEquals(JoinStep.IDLE, progress.step.value)
    }

    @Test
    fun `a link frame in the last second of the window still joins`() = runTest {
        val code = showCode()
        join.clock = { join.codeShownAt!! + LinkCodec.VALIDITY_SECONDS * 1000 }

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
        const val LINK_DID = "did:peer:link"
        const val MAIN_DID = "did:peer:main"
    }
}
