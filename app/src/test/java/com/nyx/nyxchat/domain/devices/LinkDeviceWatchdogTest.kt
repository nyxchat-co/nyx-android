package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.model.InviteKeys
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.domain.sync.SyncWire
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.whistle.MailboxHold
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class LinkDeviceWatchdogTest {

    private class Book(private val rows: MutableList<OwnDevice> = mutableListOf(), private val inner: DeviceBook = mock()) : DeviceBook by inner {
        val devices: List<OwnDevice> get() = rows
        val debts = mutableListOf<OwnDevice>()
        var afterLookup: suspend () -> Unit = {}
        val listed = mutableSetOf<String>()
        override suspend fun isListed(ownDeviceId: String) = ownDeviceId in listed
        override suspend fun ownDevices() = rows.toList()
        override suspend fun ownDeviceById(id: String) = rows.firstOrNull { it.id == id }
        override suspend fun oweUnlink(device: OwnDevice) {
            debts += device
        }
        override suspend fun nameOwnDevice(id: String, name: String, platform: String): Boolean {
            val row = rows.firstOrNull { it.id == id && it.name.isEmpty() } ?: return false
            rows[rows.indexOf(row)] = row.copy(name = name, platform = platform)
            return true
        }
        override suspend fun isMain() = true
        override suspend fun putOwnDevice(device: OwnDevice) {
            rows.removeAll { it.id == device.id }
            rows += device
        }
        override suspend fun deleteOwnDevice(id: String) {
            rows.removeAll { it.id == id }
        }
        override suspend fun ownDeviceByPeerLink(linkPeerDid: String) = rows.firstOrNull { it.linkPeerDid == linkPeerDid }.also { afterLookup() }
    }

    private val code = LinkCode("did:peer:new", "ab".repeat(16), PrivacyLevel.STANDARD, "desktop", InviteKeys(ByteArray(32), ByteArray(32), 1, ByteArray(32)))
    private val book = Book()
    private var owed = 0
    private val outbox: SyncQueue = mock {
        onBlocking { owedTo(any()) } doReturn 0
    }
    private val transport: LinkTransport = mock {
        onBlocking { mintLinkDid() } doReturn "did:peer:ours"
        onBlocking { startSession(any(), any(), any()) } doReturn true
        onBlocking { send(any(), any(), any(), any()) } doReturn WireResult.ACKED
    }
    private val sync: SentSync = mock()
    private val snapshots: SnapshotSender = mock {
        onBlocking { send(any(), any()) } doSuspendableAnswer {
            it.getArgument<() -> Unit>(1)()
            true
        }
    }
    private val env: LinkEnvironment = mock {
        onBlocking { level() } doReturn PrivacyLevel.STANDARD
        onBlocking { subscribed() } doReturn true
        on { deviceName() } doReturn "Phone"
    }
    private val pending = object : PendingLinkStore {
        var link: PendingLink? = null
        var writable = true

        override fun get() = link

        override fun put(link: PendingLink): Boolean {
            if (writable) this.link = link
            return writable
        }

        override fun clear() {
            link = null
        }
    }
    private val withdrawn = mutableListOf<String>()
    private val withdrawal = DeviceWithdrawal { id, _ ->
        withdrawn += id
        emptyList()
    }
    private val roots: RootChats = RootChats { listOf(RootChat("did:peer:root", "conv", emptyList())) }

    private fun TestScope.useCase(mailboxes: MailboxHold = MailboxHold.None, book: DeviceBook = this@LinkDeviceWatchdogTest.book): LinkDeviceUseCase {
        val queue: SyncQueue = object : SyncQueue by outbox {
            override suspend fun owedTo(ownDeviceId: String) = owed
        }
        return LinkDeviceUseCase(env, transport, book, snapshots, queue, roots, withdrawal, pending, sync, backgroundScope, mailboxes)
    }

    private suspend fun LinkDeviceUseCase.linkAndAccept() {
        link(code)
        accepted("did:peer:new", LinkFrames.Accept(code.nonce, "Desk", "desktop"))
    }

    private suspend fun TestScope.passSeconds(seconds: Long) {
        advanceTimeBy(seconds * 1000)
    }

    @Test
    fun `a new device that says it gives closings is noted, and one that does not say so is not`() = runTest {
        for ((body, noted) in listOf(LinkFrames.acceptBody(code.nonce, "Desk", "desktop") to true, LinkFrames.linkBody(code.nonce, "Desk").put("platform", "desktop") to false)) {
            val inner: DeviceBook = mock()
            val useCase = useCase(book = Book(inner = inner))
            useCase.link(code)
            useCase.accepted("did:peer:new", LinkFrames.parseAccept(body)!!)
            verify(inner, times(if (noted) 1 else 0)).noteGivesClosings(code.nonce)
        }
    }

    @Test
    fun `a linked device is told the account's level, queued ahead of the snapshot that sends it`() = runTest {
        useCase().linkAndAccept()

        inOrder(sync, snapshots) {
            verify(sync).levelByItself("standard")
            verify(snapshots).send(eq(code.nonce), any())
        }
    }

    @Test
    fun `what is said in the chats is held back for the snapshot before the device counts as one that answered`() = runTest {
        var nameThen: String? = null
        outbox.stub { onBlocking { snapshotBegins(code.nonce) } doSuspendableAnswer { nameThen = book.devices.single().name } }

        useCase().linkAndAccept()

        assertEquals("", nameThen)
        assertEquals("Desk", book.devices.single().name)
    }

    @Test
    fun `Cancel drops the pair, retires its DID and stops the snapshot`() = runTest {
        val useCase = useCase()
        assertEquals(LinkDeviceUseCase.Outcome.Linked, useCase.link(code))
        assertEquals(LinkStage.WAITING, useCase.stage.value)

        useCase.cancel()
        useCase.accepted("did:peer:new", LinkFrames.Accept(code.nonce, "Desk", "desktop"))

        assertTrue(book.devices.isEmpty())
        assertEquals(LinkStage.IDLE, useCase.stage.value)
        verify(transport).retire("did:peer:ours", "did:peer:new")
        verify(snapshots, never()).send(any(), any())
    }

    @Test
    fun `A code refused for want of a subscription is told to the device that showed it, once, over a pair that is then retired`() = runTest {
        env.stub { onBlocking { subscribed() } doReturn false }
        val useCase = useCase()

        assertTrue(useCase.link(code) is LinkDeviceUseCase.Outcome.Refused)
        assertTrue(useCase.link(code) is LinkDeviceUseCase.Outcome.Refused)
        runCurrent()

        verify(transport).send(
            eq(LinkFrames.TYPE_REFUSED),
            argThat { optString("nonce") == code.nonce && optString("reason") == LinkRefusal.NO_SUBSCRIPTION.name && length() == 2 },
            eq("did:peer:ours"),
            eq("did:peer:new"),
        )
        verify(transport).retire("did:peer:ours", "did:peer:new")
        assertTrue(book.devices.isEmpty())
    }

    @Test
    fun `A pending pair that no running link owns is dropped like a Cancel, and a named one stays`() = runTest {
        book.putOwnDevice(OwnDevice("left-over", "", "desktop", main = false, linkOurDid = "did:peer:old", linkPeerDid = "did:peer:gone"))
        book.putOwnDevice(OwnDevice("linked", "Desk", "desktop", main = false, linkOurDid = "did:peer:a", linkPeerDid = "did:peer:b"))
        val useCase = useCase()

        useCase.dropStale()

        assertEquals(listOf("linked"), book.devices.map { it.id })
        assertEquals(LinkStage.IDLE, useCase.stage.value)
        verify(transport).retire("did:peer:old", "did:peer:gone")
    }

    @Test
    fun `No accept within the accept window fails the link and undoes it`() = runTest {
        val useCase = useCase()
        useCase.link(code)

        passSeconds(LinkCodec.ACCEPT_SECONDS + 10)

        assertEquals(LinkStage.FAILED, useCase.stage.value)
        assertTrue(book.devices.isEmpty())
        verify(transport).retire("did:peer:ours", "did:peer:new")
    }

    @Test
    fun `A snapshot that stops leaving fails the link`() = runTest {
        owed = 40
        val useCase = useCase()
        useCase.linkAndAccept()
        assertEquals(LinkStage.SENDING, useCase.stage.value)

        passSeconds(LinkCodec.SNAPSHOT_STALL_SECONDS + 15)

        assertEquals(LinkStage.FAILED, useCase.stage.value)
        assertTrue(book.devices.isEmpty())
    }

    @Test
    fun `A snapshot that keeps moving is not cut off, however long it takes`() = runTest {
        owed = 1000
        val useCase = useCase()
        useCase.linkAndAccept()
        backgroundScope.launch {
            while (owed > 0) {
                delay(30_000)
                owed -= 10
            }
        }

        passSeconds(LinkCodec.SNAPSHOT_STALL_SECONDS * 5)

        assertEquals(LinkStage.SENDING, useCase.stage.value)
        assertEquals(1, book.devices.size)
    }

    @Test
    fun `The link ends once the new device reports its first DID`() = runTest {
        val useCase = useCase()
        useCase.linkAndAccept()
        passSeconds(10)
        assertEquals(LinkStage.SETTLING, useCase.stage.value)

        useCase.deviceReady(code.nonce)
        passSeconds(10)

        assertEquals(LinkStage.IDLE, useCase.stage.value)
        assertEquals(1, book.devices.size)
    }

    @Test
    fun `A Maximum device is not waited on for a first DID, whatever the phone's own level is`() = runTest {
        val useCase = useCase()
        useCase.link(LinkCode(code.did, code.nonce, PrivacyLevel.MAXIMUM, code.platform, code.keys))
        useCase.accepted("did:peer:new", LinkFrames.Accept(code.nonce, "Desk", "desktop"))

        passSeconds(30)

        assertEquals(LinkStage.IDLE, useCase.stage.value)
        assertEquals(1, book.devices.size)
    }

    @Test
    fun `An undone link tells the new device to leave over the pair`() = runTest {
        val useCase = useCase()
        useCase.linkAndAccept()

        useCase.cancel()

        val body = argumentCaptor<JSONObject>()
        verify(transport).send(eq(SyncWire.TYPE), body.capture(), eq("did:peer:ours"), eq("did:peer:new"))
        assertEquals("unlink", body.firstValue.getJSONArray("items").getJSONObject(0).getString("t"))
    }

    @Test
    fun `A new device that never reports ready fails the link`() = runTest {
        val useCase = useCase()
        useCase.linkAndAccept()

        passSeconds(LinkCodec.READY_SECONDS + 20)

        assertEquals(LinkStage.FAILED, useCase.stage.value)
        assertTrue(book.devices.isEmpty())
    }

    @Test
    fun `An undo whose unlink is not taken owes it, withdraws the device and keeps the pair open`() = runTest {
        val useCase = useCase()
        useCase.linkAndAccept()
        transport.stub { onBlocking { send(eq(SyncWire.TYPE), any(), any(), any()) } doReturn WireResult.UNCONFIRMED }

        useCase.cancel()

        assertEquals(listOf(code.nonce), book.debts.map { it.id })
        assertEquals(listOf(code.nonce), withdrawn)
        verify(transport, never()).retire(any(), any())
    }

    @Test
    fun `An accept that reaches the main device after a Cancel does not bring the pair back`() = runTest {
        val useCase = useCase()
        useCase.link(code)
        book.afterLookup = { useCase.cancel() }

        useCase.accepted("did:peer:new", LinkFrames.Accept(code.nonce, "Desk", "desktop"))

        assertTrue(book.devices.isEmpty())
        verify(snapshots, never()).send(any(), any())
        assertEquals(LinkStage.IDLE, useCase.stage.value)
    }

    @Test
    fun `A scan of a code the rules refuse sends nothing, the PIN step does`() = runTest {
        env.stub { onBlocking { subscribed() } doReturn false }
        val useCase = useCase()

        assertTrue(useCase.check(LinkCodec.encode(code)) is LinkDeviceUseCase.Check.Ok)
        runCurrent()
        verify(transport, never()).send(eq(LinkFrames.TYPE_REFUSED), any(), any(), any())

        assertTrue(useCase.link(code) is LinkDeviceUseCase.Outcome.Refused)
        runCurrent()
        verify(transport).send(eq(LinkFrames.TYPE_REFUSED), any(), any(), any())
    }

    @Test
    fun `A process that died before the snapshot was queued leaves a device that is undone at the next connect`() = runTest {
        snapshots.stub { onBlocking { send(any(), any()) } doSuspendableAnswer { awaitCancellation() } }
        val died = useCase()
        died.link(code)
        backgroundScope.launch { died.accepted("did:peer:new", LinkFrames.Accept(code.nonce, "Desk", "desktop")) }
        runCurrent()

        val restarted = useCase()
        restarted.resume()

        assertTrue(book.devices.isEmpty())
        assertEquals(listOf(code.nonce), withdrawn)
        assertEquals(LinkStage.FAILED, restarted.stage.value)
        assertNull(pending.link)
    }

    @Test
    fun `A process that died while the queued snapshot was being sent leaves a link that goes on`() = runTest {
        snapshots.stub {
            onBlocking { send(any(), any()) } doSuspendableAnswer {
                it.getArgument<() -> Unit>(1)()
                awaitCancellation()
            }
        }
        owed = 40
        val died = useCase()
        died.link(code)
        backgroundScope.launch { died.accepted("did:peer:new", LinkFrames.Accept(code.nonce, "Desk", "desktop")) }
        runCurrent()

        val restarted = useCase()
        restarted.resume()

        assertEquals(LinkStage.SENDING, restarted.stage.value)
        assertEquals(1, book.devices.size)
        assertTrue(withdrawn.isEmpty())
    }

    @Test
    fun `A Cancel that comes before the snapshot is queued leaves no mark of it`() = runTest {
        val useCase = useCase()
        snapshots.stub {
            onBlocking { send(any(), any()) } doSuspendableAnswer {
                useCase.cancel()
                it.getArgument<() -> Unit>(1)()
                true
            }
        }

        useCase.linkAndAccept()

        assertNull(pending.link)
        assertEquals(LinkStage.IDLE, useCase.stage.value)
    }

    @Test
    fun `A connect does not wait for a link that is beginning`() = runTest {
        transport.stub { onBlocking { send(eq(LinkFrames.TYPE_LINK), any(), any(), any()) } doSuspendableAnswer { awaitCancellation() } }
        val useCase = useCase()
        backgroundScope.launch { useCase.link(code) }
        runCurrent()

        val connect = backgroundScope.launch { useCase.resume() }
        runCurrent()

        assertTrue(connect.isCompleted)
        assertEquals(1, book.devices.size)
        assertEquals(LinkStage.WAITING, useCase.stage.value)
    }

    @Test
    fun `A link over a mailbox is taken up when its own link comes up, and by nothing else`() = runTest {
        snapshots.stub { onBlocking { send(any(), any()) } doSuspendableAnswer { awaitCancellation() } }
        val died = useCase()
        died.link(code)
        val ours = book.devices.single().linkOurDid
        backgroundScope.launch { died.accepted("did:peer:new", LinkFrames.Accept(code.nonce, "Desk", "desktop")) }
        runCurrent()

        val restarted = useCase(MailboxHold { it == ours || it == "did:mb:other" })
        restarted.resume(up = null)
        restarted.resume(up = "did:mb:other")
        assertEquals(1, book.devices.size)
        verify(transport, never()).send(eq(SyncWire.TYPE), any(), any(), any())

        restarted.resume(up = ours)

        assertTrue(book.devices.isEmpty())
        assertEquals(LinkStage.FAILED, restarted.stage.value)
    }

    @Test
    fun `A link taken up after the snapshot was queued gets the usual time, and is undone when no DID comes`() = runTest {
        useCase().linkAndAccept()

        val restarted = useCase()
        restarted.resume()
        passSeconds(LinkCodec.READY_SECONDS / 2)
        assertEquals(1, book.devices.size)
        assertEquals(LinkStage.SETTLING, restarted.stage.value)

        passSeconds(LinkCodec.READY_SECONDS / 2 + 20)

        assertTrue(book.devices.isEmpty())
        assertNull(pending.link)
    }

    @Test
    fun `A device that is on a list is linked, and neither a restart, a stalled queue nor a Cancel undoes it`() = runTest {
        useCase().linkAndAccept()
        book.listed += code.nonce

        val restarted = useCase()
        restarted.resume()
        assertEquals(LinkStage.IDLE, restarted.stage.value)
        assertNull(pending.link)

        val second = useCase()
        second.linkAndAccept()
        owed = 40
        second.cancel()

        assertEquals(1, book.devices.size)
        assertTrue(withdrawn.isEmpty())
        assertEquals(LinkStage.IDLE, second.stage.value)
    }

    @Test
    fun `A restart with no link under way undoes nothing`() = runTest {
        book.putOwnDevice(OwnDevice("linked", "Desk", "desktop", main = false, linkOurDid = "did:peer:a", linkPeerDid = "did:peer:b"))
        val useCase = useCase()

        useCase.resume()
        useCase.left("linked")

        assertEquals(listOf("linked"), book.devices.map { it.id })
        assertEquals(LinkStage.IDLE, useCase.stage.value)
    }

    @Test
    fun `A device that gives up ends the link at once`() = runTest {
        val useCase = useCase()
        useCase.linkAndAccept()

        useCase.left(code.nonce)

        assertEquals(LinkStage.FAILED, useCase.stage.value)
        assertNull(pending.link)
    }

    @Test
    fun `A link whose mark does not reach the disk does not begin`() = runTest {
        pending.writable = false

        assertEquals(LinkDeviceUseCase.Outcome.Failed, useCase().link(code))

        assertTrue(book.devices.isEmpty())
        verify(transport).retire("did:peer:ours", "did:peer:new")
    }
}
