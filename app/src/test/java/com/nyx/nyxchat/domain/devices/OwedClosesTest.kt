package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.whistle.MailboxHold
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OwedClosesTest {

    private class Book : ClosingBook {
        val rows = LinkedHashMap<String, HeldClosing>()

        fun hold(did: String, via: String = MAIN, account: Boolean = false, device: String = "d1", link: Boolean = false) {
            rows[did] = HeldClosing(did, device, via, did.encodeToByteArray(), account, null, link)
        }

        override suspend fun of(ownDeviceId: String) = rows.values.filter { it.ownDeviceId == ownDeviceId }
        override suspend fun owed() = rows.values.filter { it.dueAt != null }.map { it.ownDeviceId }.toSet().flatMap { of(it) }
        override suspend fun dueAt(dids: List<String>, at: Long) = dids.forEach { did ->
            rows.getValue(did).let { rows[did] = HeldClosing(did, it.ownDeviceId, it.via, it.closing, it.account, at, it.link) }
        }
        override suspend fun ask() = Unit
    }

    /** What went to the mediator, frame by frame, and on which mailbox, null for the main connection. */
    private class Wire(var answer: (Int) -> CloseAnswer = ::taken) : DidCloser {
        val frames = mutableListOf<Pair<String?, List<String>>>()

        /** While set, no answer comes. */
        var held: CompletableDeferred<Unit>? = null

        override suspend fun close(closings: List<ByteArray>, mailbox: String?): CloseAnswer {
            frames += mailbox to closings.map { it.decodeToString() }
            held?.await()
            return answer(closings.size)
        }
    }

    private var now = 1_000L
    private var maximum = false
    private val book = Book()
    private val wire = Wire()
    private val mode = object : MaxAnonymityMode {
        override fun isOn() = maximum
        override val isLevelChosen = true
    }
    private val closedBoxes = mutableSetOf<String>()
    private val closes = OwedCloses(book, wire, MailboxHold(mailbox = { it.startsWith("did:box:") }, closed = { it in closedBoxes }, test = { false }), mode, { now }, { WEEK })

    private fun holdDevice() {
        book.hold("did:account", account = true)
        book.hold("did:device-1")
        book.hold("did:link", via = "did:our-link")
        book.hold("did:device-2")
    }

    private val device = OwnDevice("d1", "Desk", "desktop", main = false, linkOurDid = "did:our-link", linkPeerDid = "did:link")

    private val control: ControlOutboxRepository = mock()

    /** Whether each removal asked for the lists to go at once. */
    private val toldAtOnce = mutableListOf<Boolean>()

    private fun unlinking(): UnlinkDeviceUseCase {
        val devices: DeviceBook = mock {
            onBlocking { ownDeviceById("d1") } doReturn device
            onBlocking { isMain() } doReturn true
            onBlocking { ownDevices() } doReturn emptyList()
        }
        val withdrawal = DeviceWithdrawal { _, atOnce ->
            toldAtOnce += atOnce
            emptyList()
        }
        val unlinks: OwedUnlinks = mock { onBlocking { tell(any()) } doReturn false }
        return UnlinkDeviceUseCase(devices, withdrawal, unlinks, mock(), mock(), closes, CoroutineScope(Dispatchers.Unconfined)) { control }
    }

    @Test
    fun `a device said lost or stolen has its closings and its lists owed at once`() = runTest {
        maximum = true
        book.hold("did:device", via = "did:box:1")

        unlinking()("d1")
        assertEquals(emptySet<String>(), closes.dueMailboxes())
        verify(control, never()).flush()

        unlinking()("d1", lost = true)
        assertEquals(setOf("did:box:1"), closes.dueMailboxes())
        verify(control).flush()
        assertEquals(listOf(false, true), toldAtOnce)
    }

    @Test
    fun `a removal is finished, what is urgent with it, when the screen that asked for it is left`() = runTest {
        holdDevice()
        wire.held = CompletableDeferred()
        val screen = launch { unlinking()("d1", lost = true) }
        runCurrent()

        screen.cancel()
        wire.held?.complete(Unit)
        runCurrent()

        verify(control).flush()
    }

    @Test
    fun `a removal presents every DID of the device with the account last, and again a week later`() = runTest {
        val removals: List<suspend (UnlinkDeviceUseCase) -> Unit> = listOf({ it("d1") }, { it.left("d1") })
        for (remove in removals) {
            holdDevice()
            wire.frames.clear()

            remove(unlinking())

            assertEquals(listOf(null to listOf("did:device-1", "did:link", "did:device-2", "did:account")), wire.frames)
            // Taken: kept, and not due before its time
            closes.run(null)
            assertEquals(1, wire.frames.size)
            now += WEEK
            closes.run(null)
            assertEquals(2, wire.frames.size)
            assertEquals(4, book.rows.size)
        }
    }

    @Test
    fun `what the mediator did with a closing decides when it goes again`() = runTest {
        class Case(val name: String, val answer: (Int) -> CloseAnswer, val kept: Boolean, val againAfter: Long)
        val cases = listOf(
            Case("no connection, no close/1 or no answer", { CloseAnswer.NotTaken }, kept = true, againAfter = 0),
            Case("later", { CloseAnswer.Answered(List(it) { CloseResult.LATER }, 30) }, kept = true, againAfter = 30_000),
            Case("rate_limited", { CloseAnswer.RateLimited(20) }, kept = true, againAfter = 20_000),
            Case("unavailable", { CloseAnswer.Unavailable(10) }, kept = true, againAfter = 10_000),
            // The mediator also answers invalid for a DID it could not resolve, and a removed device cannot be asked again
            Case("invalid", { CloseAnswer.Answered(List(it) { CloseResult.INVALID }, null) }, kept = true, againAfter = WEEK),
        )
        for (case in cases) {
            book.rows.clear()
            book.hold("did:device")
            wire.answer = case.answer
            closes.owe("d1")
            closes.run(null)
            wire.frames.clear()
            wire.answer = ::taken

            assertEquals(case.name, case.kept, book.rows.isNotEmpty())
            if (case.againAfter > 0) {
                now += case.againAfter - 1
                closes.run(null)
                assertEquals(case.name, 0, wire.frames.size)
                now += 1
            }
            closes.run(null)
            assertEquals(case.name, if (case.kept) 1 else 0, wire.frames.size)
        }
    }

    @Test
    fun `a frame the store could not take twice is halved`() = runTest {
        repeat(LinkItems.MAX_CLOSINGS) { book.hold("did:device-$it") }
        wire.answer = { CloseAnswer.Unavailable(null) }
        closes.owe("d1")
        repeat(3) {
            closes.run(null)
            now += WEEK
        }

        assertEquals(listOf(LinkItems.MAX_CLOSINGS, LinkItems.MAX_CLOSINGS, LinkItems.MAX_CLOSINGS / 2), wire.frames.map { it.second.size })
    }

    @Test
    fun `below Maximum a DID on a mailbox is owed, and the account DID waits for it`() = runTest {
        book.hold("did:account", account = true)
        book.hold("did:device", via = "did:box:1")

        closes.owe("d1")
        // Owed with the removal, so the sweep dials the mailbox before any run
        assertEquals(setOf("did:box:1"), closes.dueMailboxes())
        closes.run(null)
        assertEquals(emptyList<Any>(), wire.frames)

        closes.run("did:box:1")
        closes.run(null)

        assertEquals(listOf("did:box:1" to listOf("did:device"), null to listOf("did:account")), wire.frames)
    }

    @Test
    fun `below Maximum the closing of a link pair that is a mailbox goes on the main connection`() = runTest {
        book.hold("did:account", account = true)
        book.hold("did:link", via = "did:box:link", link = true)

        closes.owe("d1")
        closes.run(null)

        assertEquals(listOf(null to listOf("did:link", "did:account")), wire.frames)
    }

    @Test
    fun `at Maximum what needs no mailbox is presented on the main connection, the account DID after it`() = runTest {
        maximum = true
        book.hold("did:account", account = true)
        book.hold("did:device-1")
        book.hold("did:link", via = "did:our-link", link = true)
        book.hold("did:device-2", via = "did:box:2")
        // A device whose DIDs are all on mailboxes
        book.hold("did:device-3", via = "did:box:3", device = "d2")

        closes.owe("d1")
        closes.owe("d2")
        closes.run(null)

        assertEquals(listOf(null to listOf("did:device-1", "did:link", "did:account")), wire.frames)
        assertEquals(emptySet<String>(), closes.dueMailboxes())

        // Lowered later
        maximum = false
        closes.run(null)
        assertEquals(setOf("did:box:2", "did:box:3"), closes.dueMailboxes())
    }

    @Test
    fun `at Maximum a closing goes on its own mailbox's link`() = runTest {
        maximum = true
        book.hold("did:account", account = true)
        book.hold("did:device-1", via = "did:box:1")
        book.hold("did:device-2", via = "did:box:2")

        closes.owe("d1")
        closes.run(null)
        closes.run("did:box:1")
        assertEquals(emptyList<Any>(), wire.frames)
        assertEquals(emptySet<String>(), closes.dueMailboxes())

        closes.owe("d1", atOnce = true)
        assertEquals(setOf("did:box:1", "did:box:2"), closes.dueMailboxes())
        closes.run(null)
        closes.run("did:box:1")

        assertEquals(listOf("did:box:1" to listOf("did:device-1")), wire.frames)
        assertEquals(setOf("did:box:2"), closes.dueMailboxes())
    }

    @Test
    fun `a level lowered and raised again changes nothing of what is still held`() = runTest {
        maximum = true
        book.hold("did:device-1", via = "did:box:1")
        book.hold("did:device-2", via = "did:box:2")
        closes.owe("d1")

        // Below Maximum for a moment, with one mailbox's link up
        maximum = false
        closes.run("did:box:1")
        maximum = true
        closes.run("did:box:2")

        assertEquals(listOf("did:box:1" to listOf("did:device-1")), wire.frames)
        assertEquals(emptySet<String>(), closes.dueMailboxes())
    }

    @Test
    fun `a held closing the mediator did not take stays held, and waits in memory`() = runTest {
        val answers = listOf<Pair<String, (Int) -> CloseAnswer>>(
            "rate_limited" to { CloseAnswer.RateLimited(20) },
            "unavailable" to { CloseAnswer.Unavailable(20) },
            "later" to { CloseAnswer.Answered(List(it) { CloseResult.LATER }, 20) },
        )
        for ((name, answer) in answers) {
            book.rows.clear()
            maximum = true
            // More than one frame takes: one of them is in none
            repeat(LinkItems.MAX_CLOSINGS + 1) { book.hold("did:$name-$it", via = "did:box:1") }
            closes.owe("d1")
            maximum = false
            wire.answer = answer
            closes.run("did:box:1")
            wire.answer = ::taken
            wire.frames.clear()

            // Below Maximum it waits as long as it was told
            closes.run("did:box:1")
            assertEquals(name, emptyList<Any>(), wire.frames)
            assertEquals(name, emptySet<String>(), closes.dueMailboxes())
            // Raised, it is the person's to say again, and still marked as held
            maximum = true
            now += 20_000
            closes.run("did:box:1")
            assertEquals(name, emptyList<Any>(), wire.frames)
            assertEquals(name, LinkItems.MAX_CLOSINGS + 1, book.rows.values.count { it.dueAt == HELD_BACK })
            maximum = false
            closes.run("did:box:1")
            assertEquals(name, LinkItems.MAX_CLOSINGS + 1, wire.frames.sumOf { it.second.size })
        }
    }

    @Test
    fun `a closing whose mailbox is closed is neither dialled for nor waited for`() = runTest {
        book.hold("did:account", account = true)
        book.hold("did:device")
        book.hold("did:of-a-deleted-chat", via = "did:box:gone")
        closedBoxes += "did:box:gone"

        closes.owe("d1")
        assertEquals(emptySet<String>(), closes.dueMailboxes())
        closes.run(null)

        assertEquals(listOf(null to listOf("did:device", "did:account")), wire.frames)
    }

    @Test
    fun `at Maximum the account DID goes only where another DID of its device takes the main connection`() = runTest {
        maximum = true
        // Linked at Maximum: every DID but the account's is on a mailbox, the link pair's too
        book.hold("did:account", account = true)
        book.hold("did:device", via = "did:box:1")
        book.hold("did:link", via = "did:box:link", link = true)
        // Linked below it
        book.hold("did:other-account", account = true, device = "d2")
        book.hold("did:other-device", device = "d2")
        book.hold("did:other-link", via = "did:our-link", device = "d2", link = true)

        closes.owe("d1", atOnce = true)
        closes.owe("d2", atOnce = true)
        // The link pair's closing goes on the link itself, which is how the device learns that it was removed
        for (up in listOf(null, "did:box:1", "did:box:link", null)) closes.run(up)

        assertEquals(
            listOf(
                null to listOf("did:other-device", "did:other-link", "did:other-account"),
                "did:box:1" to listOf("did:device"),
                "did:box:link" to listOf("did:link"),
            ),
            wire.frames,
        )
    }

    @Test
    fun `a removed device said lost afterwards has its held closings presented and what waits sent`() = runTest {
        maximum = true
        book.hold("did:device", via = "did:box:1")
        closes.owe("d1")
        val devices: DeviceBook = mock { onBlocking { isMain() } doReturn true }
        val removals: RemovalState = mock()

        DeclareLostUseCase(devices, removals, closes, CoroutineScope(Dispatchers.Unconfined)) { control }()

        verify(removals).tellNow()
        verify(control).flush()
        assertEquals(setOf("did:box:1"), closes.dueMailboxes())
    }

    private companion object {
        const val MAIN = "did:our-root"
        const val WEEK = 7L * 24 * 60 * 60 * 1000

        fun taken(sent: Int): CloseAnswer = CloseAnswer.Answered(List(sent) { CloseResult.OK }, null)
    }
}
