package com.nyx.nyxchat.domain.message.usecase

import android.util.Log
import com.nyx.nyxchat.domain.attachment.model.OutboxReplay
import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.model.UpdateRequired
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.util.LogCapture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.concurrent.atomic.AtomicInteger

/**
 * Unit tests for [RetryFailedMessagesUseCase].
 *
 * The contracts pinned here:
 *  1. The outbox replays oldest first, so a conversation written offline arrives in the shape the
 *     sender saw it rather than backwards.
 *  2. A message that has spent its budget is passed over instead of being pushed at the socket on
 *     every reconnect for the life of the install — and gets that budget back once it succeeds or
 *     leaves the outbox.
 *  3. A flapping connection cannot start a second sweep on top of the one already running.
 *  4. An outage or a cancellation mid-pass charges nobody, so one bad connection cannot exhaust
 *     the whole outbox's budget and strand messages that were never undeliverable.
 *  5. An attachment message whose replay needs a transfer job waits for the app to be visible,
 *     uncharged, and goes once it is; one past its window is left for the user's Resend.
 */
class RetryFailedMessagesUseCaseTest {

    private companion object {
        const val OLDEST_ID = "message-oldest"
        const val NEWEST_ID = "message-newest"
    }

    private val messageRepository: MessageRepository = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val transfers: AttachmentTransferRepository = mock()
    private val connected = MutableStateFlow(true)

    /** The app's visibility as a test sets it, and its returns to the foreground. */
    private class FakeAppVisibility : AppVisibility {
        var visible = true
        override val starts = MutableSharedFlow<Unit>()
        override val stops = MutableSharedFlow<Unit>()
        override fun isVisible(): Boolean = visible
    }

    private val visibility = FakeAppVisibility()

    @Before
    fun setup() {
        whenever(webSocketRepository.isConnected).thenReturn(connected)
        // Every sweep reconciles stranded SENDING rows first. Left unstubbed, Mockito hands the
        // suspend function a null where an Int is expected and the sweep dies on the unboxing.
        // A text, unless a test says otherwise
        transfers.stub { onBlocking { replayOf(any()) } doReturn OutboxReplay.SEND }
        // Nothing was written offline, unless a test says otherwise
        messageRepository.stub { onBlocking { heldOfflineMessages() } doReturn emptyList() }
    }

    private fun message(id: String, timestamp: Long) = Message(
        id = id,
        conversationId = "conversation-uuid-1",
        senderId = "did:key:zSenderDid00000000000",
        content = "zdravo",
        timestamp = timestamp,
        status = MessageStatus.FAILED,
        type = MessageType.TEXT,
    )

    private val whistleRepository: com.nyx.nyxchat.domain.whistle.repository.WhistleRepository = mock {
        onBlocking { resendOpen(org.mockito.kotlin.any()) } doReturn com.nyx.nyxchat.domain.whistle.model.WhistleOpenResend.NOT_AN_OPEN
        onBlocking { isOpenUnconfirmed(org.mockito.kotlin.any()) } doReturn false
    }

    private fun useCase(
        resendMessageUseCase: ResendMessageUseCase = ResendMessageUseCase(messageRepository, whistleRepository),
        mailboxes: MailboxHold = MailboxHold.None,
    ) = RetryFailedMessagesUseCase(messageRepository, resendMessageUseCase, webSocketRepository, transfers, visibility, mailboxes = mailboxes)

    @Test
    fun `a message of a held mailbox waits for its link, which sends what failed there and nothing else`() = runTest {
        val held = message(OLDEST_ID, 1_000L).copy(senderId = "did:mb:one")
        val other = message(NEWEST_ID, 2_000L)
        whenever(messageRepository.getFailedMessages()).thenReturn(listOf(held, other))
        whenever(messageRepository.resendMessage(OLDEST_ID)).thenReturn(held.copy(status = MessageStatus.SENT))
        whenever(messageRepository.resendMessage(NEWEST_ID)).thenReturn(other.copy(status = MessageStatus.SENT))
        whenever(messageRepository.getMessage(OLDEST_ID)).thenReturn(held)
        whenever(messageRepository.getMessage(NEWEST_ID)).thenReturn(other)
        val useCase = useCase(mailboxes = MailboxHold { it == "did:mb:one" })

        useCase()

        verify(messageRepository).resendMessage(NEWEST_ID)
        verify(messageRepository, never()).resendMessage(OLDEST_ID)

        useCase.fromMailbox("did:mb:one")

        verify(messageRepository).resendMessage(OLDEST_ID)
        verify(messageRepository, times(1)).resendMessage(NEWEST_ID)
        // An account on mailboxes alone has no other pass that settles what a killed process left in SENDING
        verify(messageRepository).failStaleSendingMessages(any())
        verify(messageRepository).failStaleSendingMessagesOf(org.mockito.kotlin.eq("did:mb:one"), any())
    }

    @Test
    fun `should replay the outbox in the order the repository hands it over`() = runTest {
        // Given - the repository contract is oldest first
        whenever(messageRepository.getFailedMessages()).thenReturn(
            listOf(message(OLDEST_ID, 1_000L), message(NEWEST_ID, 2_000L)),
        )
        whenever(messageRepository.getMessage(OLDEST_ID)).thenReturn(message(OLDEST_ID, 1_000L))
        whenever(messageRepository.getMessage(NEWEST_ID)).thenReturn(message(NEWEST_ID, 2_000L))
        whenever(messageRepository.resendMessage(OLDEST_ID))
            .thenReturn(message(OLDEST_ID, 1_000L).copy(status = MessageStatus.SENT))
        whenever(messageRepository.resendMessage(NEWEST_ID))
            .thenReturn(message(NEWEST_ID, 2_000L).copy(status = MessageStatus.SENT))

        // When
        val result = useCase()()

        // Then
        assertEquals(2, result.attempted)
        assertEquals(2, result.resent)
        val order = inOrder(messageRepository)
        order.verify(messageRepository).resendMessage(OLDEST_ID)
        order.verify(messageRepository).resendMessage(NEWEST_ID)
    }

    @Test
    fun `a replay that fails holds the later messages of its chat for the next pass, in order, and no other chat`() = runTest {
        // Given - written offline in one chat: two that failed, the second refused once, and one still held;
        // and one in another chat
        val outbox = linkedMapOf(
            "m1" to message("m1", 1_000L),
            "m2" to message("m2", 2_000L),
            "m4" to message("m4", 2_500L).copy(conversationId = "conversation-uuid-2"),
            "m3" to message("m3", 3_000L).copy(status = MessageStatus.SENDING),
        )
        var refusals = 1
        val resent = mutableListOf<String>()
        messageRepository.stub {
            onBlocking { getFailedMessages() } doSuspendableAnswer { outbox.values.filter { it.status == MessageStatus.FAILED } }
            onBlocking { heldOfflineMessages() } doSuspendableAnswer { outbox.values.filter { it.status == MessageStatus.SENDING } }
            onBlocking { failHeld(any()) } doSuspendableAnswer {
                val id = it.getArgument<String>(0)
                outbox[id] = outbox.getValue(id).copy(status = MessageStatus.FAILED)
            }
            onBlocking { getMessage(any()) } doSuspendableAnswer { outbox[it.getArgument(0)] }
            onBlocking { resendMessage(any(), any()) } doSuspendableAnswer {
                val id = it.getArgument<String>(0)
                resent += id
                if (id == "m2" && refusals-- > 0) return@doSuspendableAnswer outbox[id]
                outbox.getValue(id).copy(status = MessageStatus.SENT).also { sent -> outbox[id] = sent }
            }
        }
        val useCase = useCase()

        // When - the first pass, then the pass the new failure starts
        useCase()
        val firstPass = resent.toList()
        useCase()

        // Then - the held one was not sent ahead of the refused one but settled FAILED, out of the hold,
        // and went after it; the other chat did not wait
        assertEquals(listOf("m1", "m2", "m4"), firstPass)
        verify(messageRepository).failHeld("m3")
        assertEquals(listOf("m2", "m3"), resent.drop(firstPass.size))
    }

    @Test
    fun `a message of a whistle whose open is not confirmed is left to the open and to the user`() = runTest {
        // Given a given-up whistle's first message, FAILED, and an ordinary failed message
        val whistleMessage = message(OLDEST_ID, 1_000L).copy(conversationId = "whistle-conversation")
        whenever(messageRepository.getFailedMessages()).thenReturn(listOf(whistleMessage, message(NEWEST_ID, 2_000L)))
        whenever(messageRepository.getMessage(NEWEST_ID)).thenReturn(message(NEWEST_ID, 2_000L))
        whenever(messageRepository.resendMessage(NEWEST_ID))
            .thenReturn(message(NEWEST_ID, 2_000L).copy(status = MessageStatus.SENT))
        whistleRepository.stub { onBlocking { isOpenUnconfirmed("whistle-conversation") } doReturn true }
        val sweep = useCase()

        // When the sweep runs over and over, as every connect and every new failure makes it
        val results = List(RetryFailedMessagesUseCase.MAX_ATTEMPTS_PER_MESSAGE + 2) { sweep() }

        // Then the whistle message never reaches the open, and is neither charged nor counted
        verify(whistleRepository, never()).resendOpen("whistle-conversation")
        verify(messageRepository, never()).getMessage(OLDEST_ID)
        verify(messageRepository, never()).resendMessage(OLDEST_ID)
        assertTrue(results.all { it.skipped == 0 })
        assertTrue(sweep.hasBudgetLeft(OLDEST_ID))
    }

    @Test
    fun `a message that fails while the connection holds starts a sweep, once the connect sweep has run`() = runTest {
        // Given a connection that came with one message already failed, and the sweep watching for more
        val failedIds = MutableStateFlow(setOf(OLDEST_ID))
        whenever(messageRepository.observeFailedMessageIds()).thenReturn(failedIds)
        whenever(messageRepository.getFailedMessages()).thenReturn(emptyList())
        val watch = launch { useCase().sweepOnNewFailuresUntilCancelled() }
        runCurrent()
        verify(messageRepository, never()).getFailedMessages()

        // When a send ends FAILED
        failedIds.value = setOf(OLDEST_ID, NEWEST_ID)
        testScheduler.advanceTimeBy(RetryFailedMessagesUseCase.NEW_FAILURE_SETTLE_MS + 1)
        runCurrent()

        // Then the outbox is swept at once, not at the next reconnect
        verify(messageRepository, times(1)).getFailedMessages()
        watch.cancelAndJoin()
    }

    @Test
    fun `a message that fails again after its replay starts no further sweep`() = runTest {
        // Given a failed message that the sweep takes and fails again
        val failedIds = MutableStateFlow(emptySet<String>())
        whenever(messageRepository.observeFailedMessageIds()).thenReturn(failedIds)
        whenever(messageRepository.getFailedMessages()).thenReturn(emptyList())
        val watch = launch { useCase().sweepOnNewFailuresUntilCancelled() }
        runCurrent()
        failedIds.value = setOf(NEWEST_ID)
        testScheduler.advanceTimeBy(RetryFailedMessagesUseCase.NEW_FAILURE_SETTLE_MS + 1)
        runCurrent()
        verify(messageRepository, times(1)).getFailedMessages()

        // When the replay moves it out of FAILED and it ends there again
        failedIds.value = emptySet()
        runCurrent()
        failedIds.value = setOf(NEWEST_ID)
        testScheduler.advanceTimeBy(RetryFailedMessagesUseCase.NEW_FAILURE_SETTLE_MS + 1)
        runCurrent()

        // Then nothing loops on it: it waits for the next reconnect
        verify(messageRepository, times(1)).getFailedMessages()
        watch.cancelAndJoin()
    }

    @Test
    fun `should replay the messages held offline from SENDING, in the order written beside the failed ones`() = runTest {
        // Given a failed message between two written offline and held SENDING for the connection
        val heldFirst = message("held-1", 1_000L).copy(status = MessageStatus.SENDING)
        val heldLast = message("held-3", 3_000L).copy(status = MessageStatus.SENDING)
        whenever(messageRepository.heldOfflineMessages()).thenReturn(listOf(heldFirst, heldLast))
        whenever(messageRepository.getFailedMessages()).thenReturn(listOf(message("failed-2", 2_000L)))
        whenever(messageRepository.getMessage("failed-2")).thenReturn(message("failed-2", 2_000L))
        whenever(messageRepository.resendHeld(any())).thenAnswer { inv ->
            message(inv.getArgument(0), 0L).copy(status = MessageStatus.SENT)
        }
        whenever(messageRepository.resendMessage("failed-2")).thenReturn(message("failed-2", 2_000L).copy(status = MessageStatus.SENT))

        // When the connection's sweep runs
        val result = useCase()()

        // Then all three go in the order they were written, the held ones from SENDING
        val order = inOrder(messageRepository)
        order.verify(messageRepository).resendHeld("held-1")
        order.verify(messageRepository).resendMessage("failed-2")
        order.verify(messageRepository).resendHeld("held-3")
        assertEquals(3, result.resent)
    }

    @Test
    fun `should replay a message held while the pass was running`() = runTest {
        // Given a first read that finds one held message and a second that finds a later one
        val first = message("held-1", 1_000L).copy(status = MessageStatus.SENDING)
        val late = message("held-2", 2_000L).copy(status = MessageStatus.SENDING)
        whenever(messageRepository.heldOfflineMessages()).thenReturn(listOf(first), listOf(first, late))
        whenever(messageRepository.getFailedMessages()).thenReturn(emptyList())
        whenever(messageRepository.resendHeld(any())).thenAnswer { inv ->
            message(inv.getArgument(0), 0L).copy(status = MessageStatus.SENT)
        }

        // When
        val result = useCase()()

        // Then each is sent once, the late one in the same pass
        verify(messageRepository, times(1)).resendHeld("held-1")
        verify(messageRepository, times(1)).resendHeld("held-2")
        assertEquals(2, result.resent)
    }

    @Test
    fun `should settle SENDING rows whatever their age in the first sweep of the process only`() = runTest {
        whenever(messageRepository.getFailedMessages()).thenReturn(emptyList())
        val sweep = useCase()

        val before = System.currentTimeMillis()
        sweep()
        sweep()

        // Then the first read every row as stale, the second only those past the timeout
        val bounds = argumentCaptor<Long>()
        verify(messageRepository, times(2)).failStaleSendingMessages(bounds.capture())
        assertTrue(bounds.firstValue >= before)
        assertTrue(bounds.secondValue <= before - RetryFailedMessagesUseCase.STALE_SENDING_TIMEOUT_MS + 5_000L)
    }

    @Test
    fun `should read the rows stranded in SENDING before it reads the failed ones`() = runTest {
        whenever(messageRepository.getFailedMessages()).thenReturn(emptyList())

        useCase()()

        val order = inOrder(messageRepository)
        order.verify(messageRepository).failStaleSendingMessages(any())
        order.verify(messageRepository).getFailedMessages()
        order.verify(messageRepository).heldOfflineMessages()
    }

    @Test
    fun `sends held for an update are settled for the replay, whatever their age, when the refusal lifts`() = runTest {
        // Given a connection whose mediator refuses this build
        val updateRequired = MutableStateFlow<UpdateRequired?>(UpdateRequired(minClient = 57))
        whenever(webSocketRepository.updateRequired).thenReturn(updateRequired)
        whenever(messageRepository.getFailedMessages()).thenReturn(emptyList())
        val release = launch { useCase().releaseHeldUntilCancelled() }
        runCurrent()
        verify(messageRepository, never()).failStaleSendingMessages(any())

        // When the mediator takes the build again
        updateRequired.value = null
        runCurrent()

        // Then rows are settled as of now, not as of a minute ago
        val bound = argumentCaptor<Long>()
        verify(messageRepository).failStaleSendingMessages(bound.capture())
        assertTrue(System.currentTimeMillis() - bound.firstValue < RetryFailedMessagesUseCase.STALE_SENDING_TIMEOUT_MS / 2)
        release.cancelAndJoin()
    }

    @Test
    fun `a reconnect that cleared the refusal before the next collector started still releases the held sends`() = runTest {
        // Given - a first connection that saw the refusal; its collector is cancelled when the socket drops
        val updateRequired = MutableStateFlow<UpdateRequired?>(UpdateRequired(minClient = 57))
        whenever(webSocketRepository.updateRequired).thenReturn(updateRequired)
        whenever(messageRepository.getFailedMessages()).thenReturn(emptyList())
        val uc = useCase()
        val first = launch { uc.releaseHeldUntilCancelled() }
        runCurrent()
        first.cancelAndJoin()
        verify(messageRepository, never()).failStaleSendingMessages(any())

        // When - the next connection's AUTH takes the build before its collector runs, so the
        // first value it reads is already null
        updateRequired.value = null
        val second = launch { uc.releaseHeldUntilCancelled() }
        runCurrent()

        // Then - the rows held under the old connection are settled as of now, whatever their age
        val bound = argumentCaptor<Long>()
        verify(messageRepository).failStaleSendingMessages(bound.capture())
        assertTrue(System.currentTimeMillis() - bound.firstValue < RetryFailedMessagesUseCase.STALE_SENDING_TIMEOUT_MS / 2)
        second.cancelAndJoin()
    }

    @Test
    fun `a disconnect that clears the refusal releases nothing, and the hold is kept for the next connection`() = runTest {
        // Given - held sends, and a connection whose mediator refuses this build
        val updateRequired = MutableStateFlow<UpdateRequired?>(UpdateRequired(minClient = 57))
        whenever(webSocketRepository.updateRequired).thenReturn(updateRequired)
        whenever(messageRepository.getFailedMessages()).thenReturn(emptyList())
        val uc = useCase()
        val first = launch { uc.releaseHeldUntilCancelled() }
        runCurrent()

        // When - disconnect() lowers isConnected, then clears the state, before the collector is cancelled
        connected.value = false
        updateRequired.value = null
        runCurrent()

        // Then - the rows stay SENDING: no pass ran
        verify(messageRepository, never()).failStaleSendingMessages(any())
        first.cancelAndJoin()

        // When - the mediator takes the build on the next connection, whose collector starts null
        connected.value = true
        val second = launch { uc.releaseHeldUntilCancelled() }
        runCurrent()

        // Then - the hold was not forgotten, so the release is the one pass that runs
        verify(messageRepository, times(1)).failStaleSendingMessages(any())
        second.cancelAndJoin()
    }

    @Test
    fun `the release runs once per refusal, whichever connection sees it clear`() = runTest {
        val updateRequired = MutableStateFlow<UpdateRequired?>(UpdateRequired(minClient = 57))
        whenever(webSocketRepository.updateRequired).thenReturn(updateRequired)
        whenever(messageRepository.getFailedMessages()).thenReturn(emptyList())
        val uc = useCase()
        val first = launch { uc.releaseHeldUntilCancelled() }
        val second = launch { uc.releaseHeldUntilCancelled() }
        runCurrent()

        updateRequired.value = null
        runCurrent()

        verify(messageRepository, times(1)).failStaleSendingMessages(any())
        first.cancelAndJoin()
        second.cancelAndJoin()
    }

    @Test
    fun `a release pass cut short by a dropped connection is left for the next one`() = runTest {
        // Given - a release pass that waits on the database when the connection drops
        val updateRequired = MutableStateFlow<UpdateRequired?>(UpdateRequired(minClient = 57))
        whenever(webSocketRepository.updateRequired).thenReturn(updateRequired)
        val gate = CompletableDeferred<Unit>()
        val passes = AtomicInteger()
        messageRepository.stub {
            onBlocking { failStaleSendingMessages(any()) } doSuspendableAnswer {
                if (passes.incrementAndGet() == 1) gate.await()
                0
            }
        }
        whenever(messageRepository.getFailedMessages()).thenReturn(emptyList())
        val uc = useCase()
        val first = launch { uc.releaseHeldUntilCancelled() }
        runCurrent()
        updateRequired.value = null
        runCurrent()
        verify(messageRepository, times(1)).failStaleSendingMessages(any())

        // When - the first connection is cancelled mid-pass, and the next one's collector starts
        first.cancelAndJoin()
        val second = launch { uc.releaseHeldUntilCancelled() }
        runCurrent()

        // Then - the pass that was cut short runs again
        verify(messageRepository, times(2)).failStaleSendingMessages(any())
        second.cancelAndJoin()
    }

    @Test
    fun `nothing is released while the mediator never refused the build`() = runTest {
        // Given
        val updateRequired = MutableStateFlow<UpdateRequired?>(null)
        whenever(webSocketRepository.updateRequired).thenReturn(updateRequired)
        val release = launch { useCase().releaseHeldUntilCancelled() }

        // When the state is set to null again
        runCurrent()
        updateRequired.value = null
        runCurrent()

        // Then
        verify(messageRepository, never()).failStaleSendingMessages(any())
        release.cancelAndJoin()
    }

    @Test
    fun `should report nothing to do when the outbox is empty`() = runTest {
        // Given
        whenever(messageRepository.getFailedMessages()).thenReturn(emptyList())

        // When
        val result = useCase()()

        // Then
        assertEquals(RetryFailedMessagesUseCase.Result(attempted = 0, resent = 0, skipped = 0), result)
    }

    @Test
    fun `should pass over a message that has spent its retry budget`() = runTest {
        // Given - one message that never goes out
        val failed = message(OLDEST_ID, 1_000L)
        whenever(messageRepository.getFailedMessages()).thenReturn(listOf(failed))
        whenever(messageRepository.getMessage(OLDEST_ID)).thenReturn(failed)
        whenever(messageRepository.resendMessage(OLDEST_ID)).thenReturn(failed)
        val useCase = useCase()

        // When - swept once per attempt in the budget, then once more
        repeat(RetryFailedMessagesUseCase.MAX_ATTEMPTS_PER_MESSAGE) { useCase() }
        val afterCap = useCase()

        // Then - a permanently undeliverable message stops costing a send on every reconnect
        assertEquals(0, afterCap.attempted)
        assertEquals(1, afterCap.skipped)
        verify(messageRepository, times(RetryFailedMessagesUseCase.MAX_ATTEMPTS_PER_MESSAGE))
            .resendMessage(OLDEST_ID)
        assertFalse(useCase.hasBudgetLeft(OLDEST_ID))
    }

    @Test
    fun `should give a message a clean budget once it finally goes out`() = runTest {
        // Given - one failure, then the connection recovers
        val failed = message(OLDEST_ID, 1_000L)
        whenever(messageRepository.getFailedMessages()).thenReturn(listOf(failed))
        whenever(messageRepository.getMessage(OLDEST_ID)).thenReturn(failed)
        whenever(messageRepository.resendMessage(OLDEST_ID))
            .thenReturn(failed)
            .thenReturn(failed.copy(status = MessageStatus.SENT))
        val useCase = useCase()

        // When
        useCase()
        val recovered = useCase()

        // Then - a message that fails again much later starts over rather than inheriting a
        // budget spent on an outage that is long over
        assertEquals(1, recovered.resent)
        assertTrue(useCase.hasBudgetLeft(OLDEST_ID))
    }

    @Test
    fun `should forget a message that is no longer failing`() = runTest {
        // Given - one failure, then the message leaves the outbox (sent elsewhere, or deleted)
        val failed = message(OLDEST_ID, 1_000L)
        whenever(messageRepository.getFailedMessages())
            .thenReturn(listOf(failed))
            .thenReturn(emptyList())
        whenever(messageRepository.getMessage(OLDEST_ID)).thenReturn(failed)
        whenever(messageRepository.resendMessage(OLDEST_ID)).thenReturn(failed)
        val useCase = useCase()

        // When
        useCase()
        useCase()

        // Then - the ledger does not grow for the life of the process
        assertTrue(useCase.hasBudgetLeft(OLDEST_ID))
    }

    @Test
    fun `should make a request that arrives during a sweep one more pass of that sweep`() = runTest {
        // Given - a sweep parked inside the repository read
        val gate = CompletableDeferred<Unit>()
        messageRepository.stub {
            onBlocking { getFailedMessages() } doSuspendableAnswer {
                gate.await()
                emptyList()
            }
        }
        val useCase = useCase()

        // When - a reconnect asks for a second sweep before the first one finishes
        val firstSweep = async { useCase() }
        runCurrent()
        val secondSweep = useCase()

        // Then - the second request starts no sweep of its own; the first one passes once more at its end
        assertEquals(RetryFailedMessagesUseCase.Result(attempted = 0, resent = 0, skipped = 0), secondSweep)

        gate.complete(Unit)
        firstSweep.await()
        verify(messageRepository, times(2)).getFailedMessages()
    }

    @Test
    fun `no log line of a failed reconcile or sweep carries a DID, the failure's text or a throwable`() = runTest {
        // Given a reconcile and an outbox read that throw, each naming a DID
        messageRepository.stub {
            onBlocking { failStaleSendingMessages(any()) } doAnswer { throw IllegalStateException("row for did:key:zPeer000 is busy") }
            onBlocking { getFailedMessages() } doAnswer { throw IllegalStateException("row for did:key:zPeer000 is gone") }
        }

        LogCapture().use { log ->
            // When
            useCase()()

            // Then both failures are logged by type only. A debug build prints a throwable
            // unsanitised, so none is attached.
            val warnings = log.lines("CHAT_MESSAGE_FLOW", Log.WARN)
            val lines = warnings.map { it.msg }
            assertTrue("Expected the reconcile failure's type in $lines", lines.contains("Could not reconcile rows stranded in SENDING: IllegalStateException"))
            assertTrue("Expected the sweep failure's type in $lines", lines.contains("Outbox sweep failed: IllegalStateException"))
            assertTrue("Expected no DID in $lines", lines.none { "did:" in it })
            assertTrue("Expected no throwable on $warnings", warnings.all { it.throwable == null })
        }
    }

    @Test
    fun `should settle rows stranded in SENDING before reading the outbox`() = runTest {
        // Given - a row abandoned mid-send by a process death; nothing else ever revisits it
        messageRepository.stub { onBlocking { failStaleSendingMessages(any()) } doReturn 1 }
        whenever(messageRepository.getFailedMessages()).thenReturn(emptyList())

        // When
        val result = useCase()()

        // Then - it is settled even when the outbox itself turns out to be empty
        assertEquals(1, result.recovered)
        verify(messageRepository).failStaleSendingMessages(any())
    }

    @Test
    fun `should stop the pass and charge nobody when the connection drops mid-sweep`() = runTest {
        // Given - three queued messages and a connection that dies on the first send
        val queued = listOf(
            message(OLDEST_ID, 1_000L),
            message("message-second", 2_000L),
            message(NEWEST_ID, 3_000L),
        )
        whenever(messageRepository.getFailedMessages()).thenReturn(queued)
        queued.forEach { whenever(messageRepository.getMessage(it.id)).thenReturn(it) }
        messageRepository.stub {
            onBlocking { resendMessage(OLDEST_ID) } doSuspendableAnswer {
                connected.value = false
                queued.first()
            }
        }
        val useCase = useCase()

        // When
        val result = useCase()

        // Then - the other two are never pushed at a socket that is gone
        assertEquals(1, result.attempted)
        assertEquals(0, result.resent)
        verify(messageRepository, never()).resendMessage("message-second")
        verify(messageRepository, never()).resendMessage(NEWEST_ID)

        // ...and nobody is charged for an outage: one bad connection must not exhaust the whole
        // outbox's budget and strand messages that were never undeliverable
        queued.forEach { assertTrue("${it.id} kept its budget", useCase.hasBudgetLeft(it.id)) }
    }

    @Test
    fun `should charge nobody when the sweep is cancelled mid-send`() = runTest {
        // Given - a send parked when the connection flaps and collectLatest cancels the sweep
        val failed = message(OLDEST_ID, 1_000L)
        whenever(messageRepository.getFailedMessages()).thenReturn(listOf(failed))
        whenever(messageRepository.getMessage(OLDEST_ID)).thenReturn(failed)
        var calls = 0
        messageRepository.stub {
            onBlocking { resendMessage(OLDEST_ID) } doSuspendableAnswer {
                calls++
                if (calls == 1) awaitCancellation()
                message(OLDEST_ID, 1_000L)
            }
        }
        val useCase = useCase()
        val cancelledSweep = launch { useCase() }
        runCurrent()

        // When
        cancelledSweep.cancelAndJoin()

        // Then - the lock is free again and the interrupted send cost the message nothing
        val afterCancel = List(RetryFailedMessagesUseCase.MAX_ATTEMPTS_PER_MESSAGE) { useCase() }
        assertTrue(
            "Every sweep after the cancellation replays the message: $afterCancel",
            afterCancel.all { it.attempted == 1 && it.skipped == 0 },
        )
        assertEquals(1, useCase().skipped)
    }

    @Test
    fun `should charge a genuine failure but not the send a cancellation interrupted`() = runTest {
        // Given - the socket stays up; the oldest message fails on its own merits, and the send of
        // the newest, in another chat so the failure does not hold it back, is still in flight when
        // each sweep is cancelled
        val oldest = message(OLDEST_ID, 1_000L)
        val newest = message(NEWEST_ID, 2_000L).copy(conversationId = "conversation-uuid-2")
        whenever(messageRepository.getFailedMessages()).thenReturn(listOf(oldest, newest))
        whenever(messageRepository.getMessage(OLDEST_ID)).thenReturn(oldest)
        whenever(messageRepository.getMessage(NEWEST_ID)).thenReturn(newest)
        whenever(messageRepository.resendMessage(OLDEST_ID)).thenReturn(oldest)
        messageRepository.stub {
            onBlocking { resendMessage(NEWEST_ID) } doSuspendableAnswer { awaitCancellation() }
        }
        val useCase = useCase()

        // When - every sweep in the budget is cancelled mid-send
        repeat(RetryFailedMessagesUseCase.MAX_ATTEMPTS_PER_MESSAGE) {
            val sweep = launch { useCase() }
            runCurrent()
            sweep.cancelAndJoin()
        }

        // Then - every cancellation caught the newest message mid-send, so each one exercised the
        // rollback rather than landing before the message was charged
        verify(messageRepository, times(RetryFailedMessagesUseCase.MAX_ATTEMPTS_PER_MESSAGE))
            .resendMessage(NEWEST_ID)

        // ...the genuine failure ran out of retries, and the interrupted send kept its budget
        assertFalse(useCase.hasBudgetLeft(OLDEST_ID))
        assertTrue(useCase.hasBudgetLeft(NEWEST_ID))
    }

    @Test
    fun `should keep charging a message that fails while the connection is fine`() = runTest {
        // Given - the socket is up, so this message failed on its own merits
        val failed = message(OLDEST_ID, 1_000L)
        whenever(messageRepository.getFailedMessages()).thenReturn(listOf(failed))
        whenever(messageRepository.getMessage(OLDEST_ID)).thenReturn(failed)
        whenever(messageRepository.resendMessage(OLDEST_ID)).thenReturn(failed)
        val useCase = useCase()

        // When - swept the full budget
        repeat(RetryFailedMessagesUseCase.MAX_ATTEMPTS_PER_MESSAGE) { useCase() }

        // Then - a permanently undeliverable message still runs out of retries
        assertFalse(useCase.hasBudgetLeft(OLDEST_ID))
    }

    /**
     * One attachment message whose replays a transfer job takes and then fails for good, as against
     * a mediator with no `blob/1`: [status] is the row as the repository holds it between sweeps.
     */
    private fun attachmentMessageFailingInItsJob(): () -> Unit {
        val failed = message(OLDEST_ID, 1_000L).copy(type = MessageType.FILE)
        var status = MessageStatus.FAILED
        transfers.stub { onBlocking { replayOf(OLDEST_ID) } doReturn OutboxReplay.TRANSFER }
        messageRepository.stub {
            onBlocking { getFailedMessages() } doSuspendableAnswer { if (status == MessageStatus.FAILED) listOf(failed) else emptyList() }
            onBlocking { getMessage(OLDEST_ID) } doSuspendableAnswer { failed.copy(status = status) }
            onBlocking { resendMessage(OLDEST_ID) } doSuspendableAnswer {
                // Handed to a transfer job: still SENDING
                status = MessageStatus.SENDING
                failed.copy(status = status)
            }
        }
        return { status = MessageStatus.FAILED }
    }

    @Test
    fun `should keep charging an attachment message that its transfer job fails for good after each replay`() = runTest {
        // Given
        val jobFailsIt = attachmentMessageFailingInItsJob()
        val useCase = useCase()

        // When - each replay hands it to a job, which fails it again before the next reconnect
        val sweeps = List(RetryFailedMessagesUseCase.MAX_ATTEMPTS_PER_MESSAGE) {
            useCase().also { jobFailsIt() }
        }
        val afterCap = useCase()

        // Then - handed over is not sent, so the budget runs out as for any dead message
        assertTrue(sweeps.all { it.attempted == 1 && it.inTransfer == 1 && it.resent == 0 })
        assertEquals(0, afterCap.attempted)
        assertEquals(1, afterCap.skipped)
        verify(messageRepository, times(RetryFailedMessagesUseCase.MAX_ATTEMPTS_PER_MESSAGE)).resendMessage(OLDEST_ID)
        assertFalse(useCase.hasBudgetLeft(OLDEST_ID))
    }

    @Test
    fun `should keep the charge of a message still in its transfer job across a sweep`() = runTest {
        // Given
        val jobFailsIt = attachmentMessageFailingInItsJob()
        val useCase = useCase()

        // When - a reconnect comes while the job still holds it, every time
        repeat(RetryFailedMessagesUseCase.MAX_ATTEMPTS_PER_MESSAGE) {
            useCase()
            useCase()
            jobFailsIt()
        }

        // Then - a sweep that finds it SENDING does not give the budget back
        assertFalse(useCase.hasBudgetLeft(OLDEST_ID))
        assertEquals(1, useCase().skipped)
    }

    @Test
    fun `should give the budget back once the transfer job sends the message`() = runTest {
        // Given - the last replay of its budget handed it to a job
        val jobFailsIt = attachmentMessageFailingInItsJob()
        val useCase = useCase()
        repeat(RetryFailedMessagesUseCase.MAX_ATTEMPTS_PER_MESSAGE - 1) {
            useCase()
            jobFailsIt()
        }
        useCase()
        assertFalse(useCase.hasBudgetLeft(OLDEST_ID))

        // When - the job sends it
        messageRepository.stub { onBlocking { getMessage(OLDEST_ID) } doReturn message(OLDEST_ID, 1_000L).copy(status = MessageStatus.SENT) }
        useCase()

        // Then - a message that fails again much later starts over
        assertTrue(useCase.hasBudgetLeft(OLDEST_ID))
    }

    // replays deferred to the foreground (docs/protocols/attachments.md, "Lifetimes")

    /** A failed attachment message whose replay [replay] says what it needs; its resend hands it to a job. */
    private fun failedAttachmentMessage(id: String, timestamp: Long, replay: OutboxReplay): Message {
        val failed = message(id, timestamp).copy(type = MessageType.FILE)
        transfers.stub { onBlocking { replayOf(id) } doReturn replay }
        messageRepository.stub {
            onBlocking { getMessage(id) } doReturn failed
            onBlocking { resendMessage(id) } doReturn failed.copy(status = if (replay == OutboxReplay.SEND) MessageStatus.SENT else MessageStatus.SENDING)
        }
        return failed
    }

    @Test
    fun `should leave a replay that needs an upload in the background as it is, not attempted and its budget untouched`() = runTest {
        // Given - the app is in the background, as when the socket outlived the user leaving the app
        visibility.visible = false
        val failed = failedAttachmentMessage(OLDEST_ID, 1_000L, OutboxReplay.TRANSFER)
        whenever(messageRepository.getFailedMessages()).thenReturn(listOf(failed))
        val useCase = useCase()

        // When - swept more often than the budget allows
        val results = List(RetryFailedMessagesUseCase.MAX_ATTEMPTS_PER_MESSAGE + 1) { useCase() }

        // Then - never handed to a job, and never charged
        assertTrue(results.all { it.attempted == 0 && it.deferred == 1 && it.skipped == 0 })
        verify(messageRepository, never()).resendMessage(any(), any())
        assertTrue(useCase.hasBudgetLeft(OLDEST_ID))
    }

    @Test
    fun `should hand a replay that needs an upload to the transfer layer while the app is visible`() = runTest {
        // Given
        val failed = failedAttachmentMessage(OLDEST_ID, 1_000L, OutboxReplay.TRANSFER)
        whenever(messageRepository.getFailedMessages()).thenReturn(listOf(failed))

        // When
        val result = useCase()()

        // Then
        assertEquals(1, result.attempted)
        assertEquals(1, result.inTransfer)
        assertEquals(0, result.deferred)
        verify(messageRepository).resendMessage(OLDEST_ID)
    }

    @Test
    fun `should replay an attachment message whose items are all uploaded in the background like a text`() = runTest {
        // Given - no job needed: its descriptor goes with the outbox
        visibility.visible = false
        val uploaded = failedAttachmentMessage(OLDEST_ID, 1_000L, OutboxReplay.SEND)
        val toUpload = failedAttachmentMessage(NEWEST_ID, 2_000L, OutboxReplay.TRANSFER)
        whenever(messageRepository.getFailedMessages()).thenReturn(listOf(uploaded, toUpload))

        // When
        val result = useCase()()

        // Then - the uploaded one is sent; no replay started a job in the background
        assertEquals(1, result.attempted)
        assertEquals(1, result.resent)
        assertEquals(1, result.deferred)
        verify(messageRepository).resendMessage(OLDEST_ID)
        verify(messageRepository, never()).resendMessage(NEWEST_ID)
    }

    @Test
    fun `should leave a replay past its window FAILED for the user's Resend, charging nothing`() = runTest {
        // Given
        val failed = failedAttachmentMessage(OLDEST_ID, 1_000L, OutboxReplay.EXPIRED)
        whenever(messageRepository.getFailedMessages()).thenReturn(listOf(failed))
        val useCase = useCase()

        // When
        val result = useCase()

        // Then - the outbox never sends it again: only a Resend does, as a new message
        assertEquals(0, result.attempted)
        assertEquals(1, result.expired)
        verify(messageRepository, never()).resendMessage(any(), any())
        assertTrue(useCase.hasBudgetLeft(OLDEST_ID))
    }

    @Test
    fun `should replay what it deferred once the app returns to the foreground, and only that`() = runTest {
        // Given - a sweep in the background deferred one replay, and a text failed on its own merits
        visibility.visible = false
        val text = message(NEWEST_ID, 2_000L)
        val failed = failedAttachmentMessage(OLDEST_ID, 1_000L, OutboxReplay.TRANSFER)
        whenever(messageRepository.getFailedMessages()).thenReturn(listOf(failed, text))
        whenever(messageRepository.getMessage(NEWEST_ID)).thenReturn(text)
        whenever(messageRepository.resendMessage(NEWEST_ID)).thenReturn(text)
        val useCase = useCase()
        assertEquals(1, useCase().deferred)
        verify(messageRepository, never()).resendMessage(OLDEST_ID)
        val watching = launch { useCase.replayDeferredUntilCancelled() }
        runCurrent()

        // When - the app comes back
        visibility.visible = true
        visibility.starts.emit(Unit)
        runCurrent()

        // Then - the deferred replay goes to its job now; the text waits for the next sweep
        verify(messageRepository).resendMessage(OLDEST_ID)
        verify(messageRepository, times(1)).resendMessage(NEWEST_ID)
        assertEquals(0, useCase().deferred)
        watching.cancelAndJoin()
    }

    @Test
    fun `should replay nothing at a foreground start when nothing was deferred`() = runTest {
        // Given
        whenever(messageRepository.getFailedMessages()).thenReturn(listOf(message(OLDEST_ID, 1_000L)))
        val watching = launch { useCase().replayDeferredUntilCancelled() }
        runCurrent()

        // When
        visibility.starts.emit(Unit)
        runCurrent()

        // Then
        verify(messageRepository, never()).getFailedMessages()
        verify(messageRepository, never()).resendMessage(any(), any())
        watching.cancelAndJoin()
    }

    @Test
    fun `should run a sweep that comes while a deferred replay runs, after it`() = runTest {
        // Given - a deferred replay held inside its resend
        visibility.visible = false
        val failed = failedAttachmentMessage(OLDEST_ID, 1_000L, OutboxReplay.TRANSFER)
        whenever(messageRepository.getFailedMessages()).thenReturn(listOf(failed))
        val useCase = useCase()
        useCase()
        val held = CompletableDeferred<Unit>()
        messageRepository.stub {
            onBlocking { resendMessage(OLDEST_ID) } doSuspendableAnswer {
                held.await()
                failed.copy(status = MessageStatus.SENDING)
            }
        }
        val watching = launch { useCase.replayDeferredUntilCancelled() }
        runCurrent()
        visibility.visible = true
        visibility.starts.emit(Unit)
        runCurrent()

        // When - a reconnect's sweep arrives meanwhile
        val sweep = async { useCase() }
        runCurrent()
        held.complete(Unit)

        // Then - it is not dropped as a duplicate of the deferred replay
        assertEquals(1, sweep.await().inTransfer)
        watching.cancelAndJoin()
    }

    @Test
    fun `should survive a repository failure without taking the connection down with it`() = runTest {
        // Given
        whenever(messageRepository.getFailedMessages()).thenThrow(IllegalStateException("database locked"))

        // When
        val result = useCase()()

        // Then - the sweep swallows it: a broken outbox must not break reconnection
        assertEquals(RetryFailedMessagesUseCase.Result(attempted = 0, resent = 0, skipped = 0), result)
    }

    @Test
    fun `the sweep behind a mailbox's link settles its rows only, whatever their age the first time`() = runTest {
        whenever(messageRepository.getFailedMessages()).thenReturn(emptyList())

        val before = System.currentTimeMillis()
        val sweeps = useCase()
        sweeps.fromMailbox("did:mb:one")
        sweeps.fromMailbox("did:mb:one")

        val bounds = argumentCaptor<Long>()
        verify(messageRepository, times(2)).failStaleSendingMessagesOf(org.mockito.kotlin.eq("did:mb:one"), bounds.capture())
        verify(messageRepository, never()).failStaleSendingMessages(any())
        assertTrue(bounds.firstValue >= before)
        assertTrue(bounds.secondValue < before)
    }
}
