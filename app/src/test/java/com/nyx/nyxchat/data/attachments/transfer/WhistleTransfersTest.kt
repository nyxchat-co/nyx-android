package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.tor.TorStatus
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import com.nyx.nyxchat.domain.whistle.MailboxReach
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import kotlin.random.Random

/**
 * [WhistleTransfers] (`docs/protocols/attachments.md`): the whistle lane runs only while the app is
 * in the foreground, pauses when it leaves, and starts again when it comes back; it never asks the
 * platform for a job. It has two loops for each conversation that has work, one that sends and one
 * that downloads, so a tap does not wait behind an upload and one account's upload holds nothing of
 * another's. The runner is scripted, so a pass is a coroutine the test ends. What the person just
 * did in one chat goes at once; everything else is taken in turn, the link dialled first.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WhistleTransfersTest {

    private class FakeVisibility : AppVisibility {
        var visible = true
        val started = MutableSharedFlow<Unit>()
        val stopped = MutableSharedFlow<Unit>()
        override fun isVisible(): Boolean = visible
        override val starts: Flow<Unit> = started
        override val stops: Flow<Unit> = stopped
    }

    private val visibility = FakeVisibility()
    private val authentications = MutableSharedFlow<String>()
    private val torStatus = MutableStateFlow<TorStatus>(TorStatus.Ready)
    private var usable = true

    /** The conversations the runner says have work: what a kick or an event wakes. */
    private val working = mutableSetOf(ACCOUNT_A)

    /** The passes the runner started, in order, and the answer each is waiting for. */
    private val passes = mutableListOf<CompletableDeferred<TransferPassResult>>()
    private val phases = mutableListOf<Set<TransferPhase>>()
    private val conversations = mutableListOf<String?>()
    private val cancelled = mutableListOf<String?>()
    private val runner: TransferRunner = mock()

    /** The account of each conversation; the whistle threads of the tests are not on mailboxes. */
    private val accounts = mutableMapOf(ACCOUNT_A to BlobAccount(DID_A, mailbox = false), ACCOUNT_B to BlobAccount(DID_B, mailbox = false))
    private val lanes = object : WhistleBlobLanes {
        override suspend fun laneOf(conversationId: String): BlobLane? = null
        override suspend fun accountOf(conversationId: String): BlobAccount? = accounts[conversationId]
    }

    /** The DIDs a turn dialled, the ones whose link does not come up, and the ones whose dial it dropped. */
    private val dialled = mutableListOf<String>()
    private val down = mutableSetOf<String>()
    private val dropped = mutableListOf<String>()
    private val writesNothing = mutableSetOf<String>()
    private var maximum = true
    private var mainSends = false

    /** Whether a conversation still has something queued, and whether that is ready for the network. */
    private var queued = true
    private val unready = mutableSetOf<String>()

    /** The conversations a preparation ran for, which uses no network and ends at once unless [preparationGate] holds it. */
    private val preparations = mutableListOf<String?>()
    private var preparationGate: CompletableDeferred<TransferPassResult>? = null

    /** The preparations announced to the runner and not yet run, at the moment each upload pass began. */
    private val announcedAtUpload = mutableListOf<Int>()
    private var announced = 0

    /** Whether each pass was one of a turn, in the order of [passes]. */
    private val inTurn = mutableListOf<Boolean>()

    /** The reach each pass ran under, in the order of [passes]. */
    private val reaches = mutableListOf<MailboxReach?>()

    /** The person sends and taps in one chat. */
    private fun WhistleTransfers.act(conversationId: String) {
        kick(conversationId)
        kickDownload(conversationId)
    }

    /** What the person did in every chat with work, one after another. */
    private fun WhistleTransfers.kickAll() = working.toList().forEach { act(it) }

    private suspend fun TestScope.transfers(drawn: Random = Random.Default): WhistleTransfers {
        runner.stub()
        val spacing = ChatSpacing({ maximum }, Random(1))
        return WhistleTransfers(
            runner = dagger.Lazy { runner },
            session = { usable },
            visibility = visibility,
            authentications = authentications,
            torStatus = torStatus,
            scope = backgroundScope,
            lanes = dagger.Lazy { lanes },
            spacing = spacing,
            links = AccountLinks(
                dial = {
                    dialled += it.did
                    it.did !in down
                },
                giveUp = { dropped += it.did },
                isUp = { it.did !in down },
                writesNothingYet = { it.did in writesNothing },
            ),
            turns = DialTurns(spacing, drawn) { testScheduler.currentTime },
            mainSends = { mainSends },
        )
    }

    private suspend fun TransferRunner.stub() {
        whenever(conversationsWithWork()).thenAnswer { working.toSet() }
        whenever(expectPreparation(anyOrNull())).thenAnswer {
            announced++
            Unit
        }
        whenever(hasNetworkWork(any(), any())).thenAnswer { it.getArgument<String>(0) !in unready }
        whenever(workAtHand(any(), any())).thenAnswer { setOfNotNull(it.getArgument<String>(0).takeIf { id -> id !in unready }) }
        whenever(leftBehind(any(), any(), any())).thenReturn(false)
        whenever(hasQueued(any(), any())).thenAnswer { queued }
        whenever(run(any(), anyOrNull(), any())).doSuspendableAnswer {
            val asked = it.getArgument<Set<TransferPhase>>(0)
            if (asked == setOf(TransferPhase.PREPARE)) {
                preparations += it.getArgument<String?>(1)
                val result = preparationGate?.await() ?: TransferPassResult.Done
                announced--
                return@doSuspendableAnswer result
            }
            pass(asked, it.getArgument(1), turn = false)
        }
        whenever(runInTurn(any(), any())).doSuspendableAnswer { pass(it.getArgument(0), it.getArgument(1), turn = true) }
        whenever(cancelRunning(anyNullable())).thenAnswer {
            cancelled += it.getArgument<String?>(0)
            passes.forEach { it.complete(TransferPassResult.Stopped) }
            Unit
        }
    }

    private suspend fun pass(asked: Set<TransferPhase>, conversationId: String?, turn: Boolean): TransferPassResult {
        val pass = CompletableDeferred<TransferPassResult>()
        if (TransferPhase.UPLOAD in asked) announcedAtUpload += announced
        reaches += MailboxReach.current()
        inTurn += turn
        passes += pass
        phases += asked
        conversations += conversationId
        return pass.await()
    }

    private fun anyNullable(): String? = org.mockito.kotlin.anyOrNull()

    /** The longest a turn's gap lasts. */
    private fun TestScope.turn() {
        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_GAP_MAX_MS + 1)
        runCurrent()
    }

    private val send = setOf(TransferPhase.UPLOAD)
    private val download = setOf(TransferPhase.DOWNLOAD)

    private companion object {
        const val ACCOUNT_A = "whistle-1"
        const val ACCOUNT_B = "whistle-2"
        const val DID_A = "did:peer:2.whistle-a"
        const val DID_B = "did:peer:2.whistle-b"
    }

    /** The passes started with [phase]s, in order. */
    private fun passesOf(phase: Set<TransferPhase>, conversationId: String = ACCOUNT_A) = passes.filterIndexed { index, _ -> phases[index] == phase && conversations[index] == conversationId }

    @Test
    fun `should neither dial nor ask for a mailbox that writes nothing yet, tapped or in turn, and take it up when it may write`() = runTest {
        // Given - two accounts, one of them a mailbox that writes nothing yet, whose link is down
        accounts[ACCOUNT_A] = BlobAccount(DID_A, mailbox = true)
        working += listOf(ACCOUNT_A, ACCOUNT_B)
        writesNothing += DID_A
        down += DID_A
        val transfers = transfers()

        // When - a tap there, and a send that waits its turn
        transfers.kickDownload(ACCOUNT_A)
        transfers.kick(ACCOUNT_A, asked = false)
        transfers.kick(ACCOUNT_B, asked = false)
        turn()
        turn()

        // Then - the other chat has its turn, and nothing is asked or dialled for the held one
        assertEquals(listOf(DID_B), dialled)
        assertTrue(passesOf(download).isEmpty())
        assertTrue(passesOf(send).isEmpty())

        // When - it may write
        writesNothing -= DID_A
        down -= DID_A
        passes.toList().forEach { it.complete(TransferPassResult.Done) }
        repeat(20) {
            advanceTimeBy(60_000)
            runCurrent()
            passes.toList().forEach { it.complete(TransferPassResult.Done) }
        }

        // Then - it is taken up with nothing else happening
        assertTrue(passesOf(download).isNotEmpty())
        assertTrue(passesOf(send).isNotEmpty())
    }

    @Test
    fun `should keep no mark of a tap or a send made in a chat that waits for its mailbox`() = runTest {
        // Given - two chats of a linked device with no mailbox yet, the person's tap and send in each
        working += ACCOUNT_B
        accounts.clear()
        val transfers = transfers()
        transfers.kickAll()
        runCurrent()
        passes.toList().forEach { it.complete(TransferPassResult.WaitForConnection) }
        runCurrent()

        // When - their mailboxes come together
        accounts[ACCOUNT_A] = BlobAccount(DID_A, mailbox = true)
        accounts[ACCOUNT_B] = BlobAccount(DID_B, mailbox = true)
        authentications.emit(DID_A)
        authentications.emit(DID_B)
        runCurrent()

        // Then - one has its turn, and the other waits for it and the gap
        assertEquals(listOf(DID_A), dialled)
        assertTrue(passesOf(download, ACCOUNT_B).isEmpty())
    }

    @Test
    fun `should tell that an account is transferring only while a pass of it runs`() = runTest {
        val transfers = transfers()
        transfers.kickAll()
        runCurrent()

        assertTrue(transfers.isTransferring(DID_A))
        assertFalse("another account's", transfers.isTransferring(DID_B))

        passes.toList().forEach { it.complete(TransferPassResult.Done) }
        runCurrent()

        assertFalse(transfers.isTransferring(DID_A))
    }

    @Test
    fun `should run a sending pass and a downloading pass when kicked in the foreground`() = runTest {
        val transfers = transfers()

        transfers.kickAll()
        runCurrent()

        assertEquals(2, passes.size)
        assertEquals(setOf(send, download), phases.toSet())
        assertEquals("each pass reads one conversation", listOf<String?>(ACCOUNT_A, ACCOUNT_A), conversations)
    }

    @Test
    fun `should run the passes of two accounts side by side, and the second account's upload is not held by the first's`() = runTest {
        // Given - two accounts with work, the first one's upload goes on for minutes
        working += ACCOUNT_B
        val transfers = transfers()
        transfers.kickAll()
        runCurrent()
        assertEquals("a sending and a downloading pass for each account", 4, passes.size)
        passesOf(send, ACCOUNT_B).single().complete(TransferPassResult.Done)
        passesOf(download, ACCOUNT_B).single().complete(TransferPassResult.Done)
        passesOf(download, ACCOUNT_A).single().complete(TransferPassResult.Done)
        runCurrent()

        // When - new work arrives for the second account while the first one's upload is still in flight
        transfers.kickAll()
        runCurrent()

        // Then - the second account's loop took it at once
        assertFalse(passesOf(send, ACCOUNT_A).single().isCompleted)
        assertEquals(2, passesOf(send, ACCOUNT_B).size)
        assertEquals("the first account's sending pass was left alone", 1, passesOf(send, ACCOUNT_A).size)
    }

    @Test
    fun `should run at most a sending and a downloading pass for one account, however often it is kicked`() = runTest {
        val transfers = transfers()

        repeat(5) { transfers.kickAll() }
        runCurrent()

        assertEquals(2, passes.size)
        assertEquals(setOf(send, download), phases.toSet())
    }

    @Test
    fun `should wake no conversation that has no work, and make loops for none`() = runTest {
        working.clear()
        val transfers = transfers()

        transfers.kick(ACCOUNT_A)
        runCurrent()

        assertTrue(passes.isEmpty())
        verify(runner).conversationsWithWork()
    }

    @Test
    fun `should run a tapped download while a pass that sends is still in flight`() = runTest {
        val transfers = transfers()
        transfers.kickAll()
        runCurrent()
        passesOf(download).single().complete(TransferPassResult.Done)
        runCurrent()

        // The upload goes on for minutes: a tap kicks the lane
        transfers.kickAll()
        runCurrent()

        assertEquals("The download loop took the tap", 2, passesOf(download).size)
        assertEquals("The sending pass was left alone", 1, passesOf(send).size)
        assertFalse(passesOf(send).single().isCompleted)
    }

    @Test
    fun `should run nothing while the app is in the background, and the passes when it returns`() = runTest {
        visibility.visible = false
        val transfers = transfers()

        transfers.kickAll()
        runCurrent()
        assertTrue("No pass in the background", passes.isEmpty())

        visibility.visible = true
        visibility.started.emit(Unit)
        turn()

        assertEquals(2, passes.size)
    }

    @Test
    fun `should pause the passes in flight when the app leaves the foreground, and resume when it returns`() = runTest {
        val transfers = transfers()
        transfers.kickAll()
        runCurrent()
        assertEquals(2, passes.size)

        visibility.visible = false
        visibility.stopped.emit(Unit)
        runCurrent()

        assertEquals("The passes were cancelled", listOf<String?>(null), cancelled)
        assertEquals(2, passes.size)

        visibility.visible = true
        visibility.started.emit(Unit)
        turn()

        assertEquals("New passes took over what was stored", 4, passes.size)
        assertEquals(listOf<String?>(ACCOUNT_A, ACCOUNT_A, ACCOUNT_A, ACCOUNT_A), conversations)
    }

    @Test
    fun `should run a pass of each loop on the authentication of a whistle link`() = runTest {
        val transfers = transfers()
        transfers.kickAll()
        runCurrent()
        passes.forEach { it.complete(TransferPassResult.WaitForConnection) }
        runCurrent()
        assertEquals(2, passes.size)

        authentications.emit(DID_A)
        runCurrent()

        assertEquals(4, passes.size)
    }

    @Test
    fun `should go over the queue once more when work arrives during a pass, never two at a time in a loop`() = runTest {
        val transfers = transfers()
        transfers.kickAll()
        runCurrent()

        transfers.kickAll()
        transfers.kickAll()
        runCurrent()
        assertEquals("One pass at a time in each loop", 2, passes.size)

        passes[0].complete(TransferPassResult.Done)
        passes[1].complete(TransferPassResult.Done)
        runCurrent()

        assertEquals("The kicks made one more pass in each loop", 4, passes.size)
        passes[2].complete(TransferPassResult.Done)
        passes[3].complete(TransferPassResult.Done)
        runCurrent()
        assertEquals(4, passes.size)
    }

    @Test
    fun `should not run a retry before Tor is ready, and run it as soon as it is`() = runTest {
        // Given - a pass that asked to come back in 30 seconds, and Tor that went down meanwhile
        val transfers = transfers()
        transfers.kickAll()
        runCurrent()
        torStatus.value = TorStatus.Failed("offline")
        passesOf(send).single().complete(TransferPassResult.Retry(30_000))
        runCurrent()

        // When - far more than the wait passes
        advanceTimeBy(600_000)
        runCurrent()

        // Then - the retry is still waiting, not spent on the outage
        assertEquals(1, passesOf(send).size)

        // When - Tor is ready again
        torStatus.value = TorStatus.Bootstrapping(50)
        runCurrent()
        assertEquals(1, passesOf(send).size)
        torStatus.value = TorStatus.Ready
        runCurrent()

        // Then
        assertEquals(2, passesOf(send).size)
    }

    @Test
    fun `should run the pass again after the wait a retry named, in the foreground`() = runTest {
        val transfers = transfers()
        transfers.kickAll()
        runCurrent()

        passesOf(send).single().complete(TransferPassResult.Retry(30_000))
        runCurrent()
        assertEquals(2, passes.size)
        advanceTimeBy(29_999)
        runCurrent()
        assertEquals("not before the wait it named", 2, passes.size)
        // The return is drawn between the wait and twice it
        advanceTimeBy(30_002)
        runCurrent()

        assertEquals(1, passesOf(download).size)
        assertEquals("Only the loop that asked for it ran again", 2, passesOf(send).size)
    }

    @Test
    fun `should hold the lane at the app lock and run it again after the PIN`() = runTest {
        val transfers = transfers()
        transfers.kickAll()
        runCurrent()

        transfers.stop()
        runCurrent()
        assertEquals(listOf<String?>(null), cancelled)

        visibility.started.emit(Unit)
        authentications.emit(DID_A)
        runCurrent()
        assertEquals("Nothing runs while stopped", 2, passes.size)

        transfers.resume()
        turn()
        assertEquals(4, passes.size)
    }

    @Test
    fun `should run no pass without a usable session`() = runTest {
        usable = false
        val transfers = transfers()

        transfers.kickAll()
        runCurrent()

        assertTrue(passes.isEmpty())
        verify(runner, never()).conversationsWithWork()
    }

    @Test
    fun `should stop the pass on one message when that message is cancelled`() = runTest {
        val transfers = transfers()
        transfers.kickAll()
        runCurrent()

        transfers.cancelRunning("message-1")

        assertEquals(listOf<String?>("message-1"), cancelled)
    }

    @Test
    fun `should touch no runner before it has work`() = runTest {
        val transfers = transfers()

        transfers.cancelRunning("message-1")
        transfers.stop()

        verify(runner, never()).cancelRunning(anyNullable())
    }

    @Test
    fun `should run the passes of that account alone on its authentication`() = runTest {
        working += ACCOUNT_B
        val transfers = transfers()
        transfers.kickAll()
        runCurrent()
        passes.forEach { it.complete(TransferPassResult.WaitForConnection) }
        runCurrent()

        authentications.emit(DID_B)
        runCurrent()

        assertEquals(listOf<String?>(ACCOUNT_B, ACCOUNT_B), conversations.drop(4))
    }

    @Test
    fun `should run the passes of the chat the person acted in and of no other`() = runTest {
        working += ACCOUNT_B
        val transfers = transfers()

        transfers.act(ACCOUNT_B)
        runCurrent()

        assertEquals(listOf<String?>(ACCOUNT_B, ACCOUNT_B), conversations)
    }

    @Test
    fun `should take nothing a tap would fetch with a send`() = runTest {
        val transfers = transfers()

        transfers.kick(ACCOUNT_A)
        runCurrent()

        assertEquals(listOf(send), phases)
    }

    @Test
    fun `should run what the person did in a mailbox chat at once, and everything after it in turns under its mailbox`() = runTest {
        accounts[ACCOUNT_A] = BlobAccount(DID_A, mailbox = true)
        val transfers = transfers()

        transfers.act(ACCOUNT_A)
        runCurrent()
        assertEquals("no turn and no dial for the person's own", listOf(false, false) to emptyList<String>(), inTurn.toList() to dialled.toList())
        queued = false
        passes.forEach { it.complete(TransferPassResult.Done) }
        authentications.emit(DID_A)
        runCurrent()
        passes.forEach { it.complete(TransferPassResult.Done) }
        visibility.started.emit(Unit)
        turn()

        assertEquals(listOf(true, true, true, true), inTurn.drop(2))
        assertEquals("a turn writes its own mailbox only", listOf<String?>(DID_A, DID_A, DID_A, DID_A), reaches.drop(2).map { it?.mailbox })
    }

    @Test
    fun `should run a mailbox chat's passes at once below Maximum, whatever called for them`() = runTest {
        maximum = false
        accounts[ACCOUNT_A] = BlobAccount(DID_A, mailbox = true)
        accounts[ACCOUNT_B] = BlobAccount(DID_B, mailbox = true)
        working += ACCOUNT_B
        val transfers = transfers()

        transfers.resume()
        runCurrent()

        assertEquals(4, passes.size)
        assertEquals("not as turns, and no link is held back from waking", listOf(false, false, false, false) to emptyList<String>(), inTurn.toList() to reaches.mapNotNull { it?.mailbox })
    }

    @Test
    fun `should use no turn and no dial for a chat with nothing ready for the network`() = runTest {
        working += ACCOUNT_B
        unready += ACCOUNT_A
        val transfers = transfers()

        transfers.resume()
        turn()

        assertEquals(listOf(DID_B), dialled)
    }

    @Test
    fun `should give the turn away when the link does not come up, and come again`() = runTest {
        working += ACCOUNT_B
        down += DID_A
        val transfers = transfers()

        transfers.resume()
        // A gap, the failed dial, the pause of the line that follows it, and the second chat's turn
        turn()
        advanceTimeBy(120_000)
        turn()
        assertEquals("the second chat was not held", listOf<String?>(ACCOUNT_B, ACCOUNT_B), conversations)
        assertEquals("a link that may still come up is left dialling", emptyList<String>(), dropped)
        passes.forEach { it.complete(TransferPassResult.Done) }
        unready += ACCOUNT_B

        down.clear()
        advanceTimeBy(300_000)
        runCurrent()

        assertEquals("and the first one had its turn again", listOf<String?>(ACCOUNT_B, ACCOUNT_B, ACCOUNT_A, ACCOUNT_A), conversations)
    }

    @Test
    fun `should drop the dial of a link that did not come up while Tor is not ready`() = runTest {
        down += DID_A
        torStatus.value = TorStatus.Bootstrapping(10)
        val transfers = transfers()

        transfers.resume()
        turn()

        assertEquals(listOf(DID_A), dropped)
    }

    @Test
    fun `should hold a mailbox chat's turn until the main lane has nothing left to send, and then for a gap`() = runTest {
        accounts[ACCOUNT_A] = BlobAccount(DID_A, mailbox = true)
        mainSends = true
        val transfers = transfers()

        transfers.kickInTurn(ACCOUNT_A)
        advanceTimeBy(5 * 60_000L)
        assertEquals(emptyList<String>(), dialled)

        mainSends = false
        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_GAP_MIN_MS - 1)
        runCurrent()
        assertEquals("not side by side with the main account's upload", emptyList<String>(), dialled)
        turn()

        assertEquals(listOf(DID_A), dialled)
    }

    @Test
    fun `should draw how long a mailbox chat waits behind a main lane that does not end`() = runTest {
        accounts[ACCOUNT_A] = BlobAccount(DID_A, mailbox = true)
        mainSends = true
        // The least that can be drawn, which is half of the longest wait
        val transfers = transfers(
            object : Random() {
                override fun nextBits(bitCount: Int): Int = 0
            },
        )

        transfers.kickInTurn(ACCOUNT_A)
        advanceTimeBy(5 * 60_000L)
        assertEquals(emptyList<String>(), dialled)
        turn()

        assertEquals(listOf(DID_A), dialled)
    }

    @Test
    fun `should take whistle chats one by one after the PIN at every level, each a gap after the one before ended`() = runTest {
        maximum = false
        working += ACCOUNT_B
        val transfers = transfers()

        transfers.resume()
        runCurrent()
        assertEquals("nothing dials together with the main account", 0, passes.size)
        turn()
        assertEquals(2, passes.size)

        turn()
        assertEquals("the next chat waits for the first one's passes to end", 2, passes.size)
        passes.forEach { it.complete(TransferPassResult.Done) }
        runCurrent()
        assertEquals("and then for a gap", 2, passes.size)
        turn()

        assertEquals(4, passes.size)
        assertEquals(setOf<String?>(ACCOUNT_A, ACCOUNT_B), conversations.toSet())
    }

    @Test
    fun `should read a new pick while the upload of its account is still in flight`() = runTest {
        val transfers = transfers()
        transfers.kickAll()
        runCurrent()
        assertEquals(1, preparations.size)

        // When - another message is sent in that chat while the upload goes on for minutes
        transfers.kickAll()
        runCurrent()

        // Then
        assertFalse(passesOf(send).single().isCompleted)
        assertEquals(2, preparations.size)
    }

    @Test
    fun `should announce a preparation before the upload beside it looks for what to wait for`() = runTest {
        preparationGate = CompletableDeferred()
        val transfers = transfers()

        transfers.kickAll()
        runCurrent()

        assertEquals(listOf(1), announcedAtUpload)
    }

    @Test
    fun `should prepare every chat at once after the PIN, since no network is used for it`() = runTest {
        working += ACCOUNT_B
        val transfers = transfers()

        transfers.resume()
        runCurrent()

        assertEquals(setOf<String?>(ACCOUNT_A, ACCOUNT_B), preparations.toSet())
    }

    @Test
    fun `should ask for its chat's upload again when a preparation ends`() = runTest {
        preparationGate = CompletableDeferred()
        val transfers = transfers()
        transfers.kickAll()
        runCurrent()
        passesOf(send).single().complete(TransferPassResult.Done)

        // When - the transcode goes on for long, then ends
        advanceTimeBy(20 * 60_000L)
        preparationGate!!.complete(TransferPassResult.Done)
        turn()

        // Then
        assertEquals(2, passesOf(send).size)
    }

    @Test
    fun `should upload the chats of a spread act one at a time, however long the first takes`() = runTest {
        accounts[ACCOUNT_A] = BlobAccount(DID_A, mailbox = true)
        accounts[ACCOUNT_B] = BlobAccount(DID_B, mailbox = true)
        working += ACCOUNT_B
        val transfers = transfers()

        // When - the share's turns came for both, and the first upload goes on
        transfers.kickInTurn(ACCOUNT_A)
        transfers.kickInTurn(ACCOUNT_B)
        turn()

        // Then - both are prepared, the second is not uploaded beside the first
        assertEquals(setOf<String?>(ACCOUNT_A, ACCOUNT_B), preparations.toSet())
        assertEquals(listOf<String?>(ACCOUNT_A), conversations)
        assertEquals("the turn dials the mailbox, then writes it only", listOf(DID_A) to listOf<String?>(DID_A), dialled.toList() to reaches.map { it?.mailbox })

        passes.single().complete(TransferPassResult.Done)
        runCurrent()
        assertEquals("a gap first", 1, passes.size)
        turn()
        assertEquals(listOf<String?>(ACCOUNT_A, ACCOUNT_B), conversations)
    }

    @Test
    fun `should run a spread act's passes at once below Maximum`() = runTest {
        maximum = false
        working += ACCOUNT_B
        val transfers = transfers()

        transfers.kickInTurn(ACCOUNT_A)
        transfers.kickInTurn(ACCOUNT_B)
        runCurrent()

        assertEquals(setOf<String?>(ACCOUNT_A, ACCOUNT_B), conversations.toSet())
    }
}
