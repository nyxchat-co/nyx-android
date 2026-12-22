package com.nyx.nyxchat.data.receipts

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/**
 * Unit tests for [DeliveredReceiptBatcher]: the hold, the batch, and what ends or empties it
 * (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"). The clock is the test's virtual one, so every bound is read as a
 * virtual instant, never as "not early".
 */
class DeliveredReceiptBatcherTest {

    private companion object {
        const val CONVERSATION = "conversation-1"
        const val OTHER_CONVERSATION = "conversation-2"
        const val PEER = "did:key:zPeer0000000000000000"
        const val OTHER_PEER = "did:key:zOtherPeer00000000000"
    }

    /** One call of the repository: when it came (virtual ms), and what it was asked to send. */
    private data class Frame(val atMs: Long, val conversationId: String, val senderDid: String, val ids: List<String>)

    private val frames = CopyOnWriteArrayList<Frame>()
    private val messages: MessageRepository = mock()
    private val stops = MutableSharedFlow<Unit>()

    private val visibility = object : AppVisibility {
        override fun isVisible(): Boolean = true
        override val starts: Flow<Unit> = emptyFlow()
        override val stops: Flow<Unit> = this@DeliveredReceiptBatcherTest.stops
    }

    /** A random whose hold is the one a test names, remembering the range it was asked for. */
    private class FixedHold(private val pick: (from: Long, until: Long) -> Long) : Random() {
        val ranges = mutableListOf<LongRange>()

        override fun nextBits(bitCount: Int): Int = 0

        override fun nextLong(from: Long, until: Long): Long {
            ranges += from until until
            return pick(from, until)
        }
    }

    /** What the repository does on its next call: nothing, or a throw, whole or for one sender. */
    @Volatile private var failure: Throwable? = null

    @Volatile private var failureFor: String? = null

    private fun conversation(type: ConversationType) = Conversation(
        id = CONVERSATION,
        name = "Bob",
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = type,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )

    /** A batcher over conversations of [type]: the hold is a whistle thread's, a frame of the user releases the receipts of anything else. */
    private suspend fun TestScope.batcher(random: Random = Random(7), type: ConversationType = ConversationType.WHISTLE): DeliveredReceiptBatcher {
        whenever(messages.getConversationById(any())).thenReturn(conversation(type))
        // The repository notes each call at the virtual instant it came
        whenever(messages.sendDeliveredReceipt(any(), any(), any())).thenAnswer { invocation ->
            val senderDid = invocation.getArgument<String>(1)
            val thrown = failure
            if (thrown != null && (failureFor == null || failureFor == senderDid)) throw thrown
            frames += Frame(currentTime, invocation.getArgument(0), senderDid, invocation.getArgument<List<String>>(2))
            Unit
        }
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob(backgroundScope.coroutineContext[Job]))
        return DeliveredReceiptBatcher(dagger.Lazy { messages }, visibility, scope, random)
    }

    // a contact's receipt rides behind a frame of the user

    @Test
    fun `should send a contact's receipt on no timer, however long it waits`() = runTest {
        val batcher = batcher(type = ConversationType.DIRECT)

        batcher.enqueue(CONVERSATION, PEER, "a")
        advanceTimeBy(1_000_000)
        runCurrent()

        assertEquals(emptyList<Frame>(), frames.toList())
    }

    @Test
    fun `should send the receipts owed to a peer as one frame right behind a frame of the user to that peer`() = runTest {
        val batcher = batcher(type = ConversationType.DIRECT)
        batcher.enqueue(CONVERSATION, PEER, "a")
        batcher.enqueue(CONVERSATION, PEER, "b")
        batcher.enqueue(CONVERSATION, OTHER_PEER, "c")
        batcher.enqueue(OTHER_CONVERSATION, PEER, "d")
        runCurrent()

        batcher.releaseBehind(CONVERSATION, PEER)
        runCurrent()

        assertEquals(listOf(Frame(0, CONVERSATION, PEER, listOf("a", "b"))), frames.toList())
    }

    @Test
    fun `should send nothing for a frame of the user to a peer that is owed no receipt, and send a receipt once`() = runTest {
        val batcher = batcher(type = ConversationType.DIRECT)
        batcher.enqueue(CONVERSATION, PEER, "a")
        runCurrent()

        batcher.releaseBehind(CONVERSATION, OTHER_PEER)
        batcher.releaseBehind(CONVERSATION, PEER)
        batcher.releaseBehind(CONVERSATION, PEER)
        runCurrent()

        assertEquals(listOf(Frame(0, CONVERSATION, PEER, listOf("a"))), frames.toList())
    }

    @Test
    fun `should leave a contact's receipt when the app leaves the foreground, and send a whistle thread's`() = runTest {
        val contacts = batcher(type = ConversationType.DIRECT)
        contacts.enqueue(CONVERSATION, PEER, "a")
        runCurrent()
        contacts.flushNow()
        assertEquals(emptyList<Frame>(), frames.toList())

        val whistle = batcher(type = ConversationType.WHISTLE)
        whistle.enqueue(CONVERSATION, OTHER_PEER, "b")
        runCurrent()
        whistle.flushNow()
        assertEquals(listOf(Frame(0, CONVERSATION, OTHER_PEER, listOf("b"))), frames.toList())
    }

    // a whistle thread's hold

    @Test
    fun `should hold a receipt for a random time of 2 to 8 seconds`() = runTest {
        // Given a random that records the range the batcher asks it for
        val random = FixedHold { from, _ -> from }
        val batcher = batcher(random)

        // When
        batcher.enqueue(CONVERSATION, PEER, "a")

        // Then the range is 2 000 to 8 000 ms, both ends included
        runCurrent()
        assertEquals(2_000L..8_000L, random.ranges.single())
    }

    @Test
    fun `should send nothing before the shortest hold and the frame at exactly it`() = runTest {
        // Given the shortest hold the random can give
        val batcher = batcher(FixedHold { from, _ -> from })

        // When
        batcher.enqueue(CONVERSATION, PEER, "a")
        advanceTimeBy(1_999)
        runCurrent()
        val before = frames.toList()
        advanceTimeBy(1)
        runCurrent()

        // Then
        assertEquals(emptyList<Frame>(), before)
        assertEquals(listOf(Frame(2_000, CONVERSATION, PEER, listOf("a"))), frames.toList())
    }

    @Test
    fun `should send the frame at exactly the longest hold and never later`() = runTest {
        // Given the longest hold the random can give
        val batcher = batcher(FixedHold { _, until -> until - 1 })

        // When
        batcher.enqueue(CONVERSATION, PEER, "a")
        advanceTimeBy(7_999)
        runCurrent()
        val before = frames.toList()
        advanceTimeBy(1)
        runCurrent()

        // Then
        assertEquals(emptyList<Frame>(), before)
        assertEquals(listOf(Frame(8_000, CONVERSATION, PEER, listOf("a"))), frames.toList())
    }

    @Test
    fun `should send every frame of many pairs inside the window whatever the random gives`() = runTest {
        // Given 200 pairs enqueued at once, with a seeded random
        val batcher = batcher(Random(42))

        // When
        repeat(200) { batcher.enqueue("conversation-$it", PEER, "id") }
        advanceTimeBy(8_000)
        runCurrent()

        // Then each went out once, at a virtual instant in 2 000..8 000, and the holds are not all one value
        assertEquals(200, frames.size)
        assertTrue("a frame outside the window: ${frames.map { it.atMs }.distinct()}", frames.all { it.atMs in 2_000L..8_000L })
        assertTrue("the holds do not spread", frames.map { it.atMs }.distinct().size > 50)
    }

    @Test
    fun `should send the ids that arrive inside one hold as one frame, and not stretch the hold`() = runTest {
        // Given a hold of 2 s
        val batcher = batcher(FixedHold { from, _ -> from })

        // When three messages arrive inside it, the last one near its end
        batcher.enqueue(CONVERSATION, PEER, "a")
        advanceTimeBy(900)
        batcher.enqueue(CONVERSATION, PEER, "b")
        advanceTimeBy(1_000)
        batcher.enqueue(CONVERSATION, PEER, "c")
        advanceTimeBy(1_000)
        runCurrent()

        // Then one frame with the three ids, at the end of the first message's hold
        assertEquals(listOf(Frame(2_000, CONVERSATION, PEER, listOf("a", "b", "c"))), frames.toList())
    }

    @Test
    fun `should start a new hold for an id that comes after the frame went out`() = runTest {
        // Given
        val batcher = batcher(FixedHold { from, _ -> from })
        batcher.enqueue(CONVERSATION, PEER, "a")
        advanceTimeBy(2_000)
        runCurrent()

        // When
        batcher.enqueue(CONVERSATION, PEER, "b")
        advanceTimeBy(2_000)
        runCurrent()

        // Then
        assertEquals(
            listOf(Frame(2_000, CONVERSATION, PEER, listOf("a")), Frame(4_000, CONVERSATION, PEER, listOf("b"))),
            frames.toList(),
        )
    }

    @Test
    fun `should owe an id once, however often it is queued`() = runTest {
        // Given a message whose receipt is queued by its first run and again by a replay
        val batcher = batcher(FixedHold { from, _ -> from })

        // When
        batcher.enqueue(CONVERSATION, PEER, "a")
        batcher.enqueue(CONVERSATION, PEER, "a")
        advanceTimeBy(2_000)
        runCurrent()

        // Then
        assertEquals(listOf(listOf("a")), frames.map { it.ids })
    }

    @Test
    fun `should ignore an empty id and a blank sender`() = runTest {
        // Given
        val batcher = batcher(FixedHold { from, _ -> from })

        // When
        batcher.enqueue(CONVERSATION, PEER, "")
        batcher.enqueue(CONVERSATION, "  ", "a")
        advanceTimeBy(10_000)
        runCurrent()
        batcher.flushNow()

        // Then
        assertEquals(emptyList<Frame>(), frames.toList())
    }

    // what is never merged

    @Test
    fun `should never put receipts of different senders or conversations in one frame`() = runTest {
        // Given the same id owed in four ways: two senders in one conversation, and one sender in two
        val batcher = batcher(FixedHold { from, _ -> from })

        // When
        batcher.enqueue(CONVERSATION, PEER, "a")
        batcher.enqueue(CONVERSATION, OTHER_PEER, "b")
        batcher.enqueue(OTHER_CONVERSATION, PEER, "c")
        batcher.enqueue(CONVERSATION, PEER, "d")
        advanceTimeBy(2_000)
        runCurrent()

        // Then each pair has its own frame, to its own DID
        assertEquals(
            listOf(
                Frame(2_000, CONVERSATION, PEER, listOf("a", "d")),
                Frame(2_000, CONVERSATION, OTHER_PEER, listOf("b")),
                Frame(2_000, OTHER_CONVERSATION, PEER, listOf("c")),
            ),
            frames.toList(),
        )
    }

    // at most 64 ids to a frame

    @Test
    fun `should send 64 ids as one frame and 65 as two`() = runTest {
        // Given
        val batcher = batcher(FixedHold { from, _ -> from })
        val ids = (1..65).map { "id-$it" }

        // When 64 are owed, then one more pair is owed 65
        ids.take(64).forEach { batcher.enqueue(CONVERSATION, PEER, it) }
        ids.forEach { batcher.enqueue(OTHER_CONVERSATION, PEER, it) }
        advanceTimeBy(2_000)
        runCurrent()

        // Then
        val first = frames.filter { it.conversationId == CONVERSATION }
        assertEquals(listOf(ids.take(64)), first.map { it.ids })
        val second = frames.filter { it.conversationId == OTHER_CONVERSATION }
        assertEquals(listOf(ids.take(64), ids.drop(64)), second.map { it.ids })
    }

    @Test
    fun `should split a long flush into frames of at most 64 ids in order, with no id lost or repeated`() = runTest {
        // Given 300 ids owed to one sender
        val batcher = batcher()
        val ids = (1..300).map { "id-$it" }
        ids.forEach { batcher.enqueue(CONVERSATION, PEER, it) }

        // When
        runCurrent()
        batcher.flushNow()

        // Then
        assertEquals(listOf(64, 64, 64, 64, 44), frames.map { it.ids.size })
        assertEquals(ids, frames.flatMap { it.ids })
    }

    // flushNow

    @Test
    fun `should send everything owed at once on flushNow, and nothing again when the holds would have ended`() = runTest {
        // Given receipts owed to two senders, a minute before their holds end
        val batcher = batcher(FixedHold { _, until -> until - 1 })
        batcher.enqueue(CONVERSATION, PEER, "a")
        batcher.enqueue(CONVERSATION, OTHER_PEER, "b")

        // When
        runCurrent()
        batcher.flushNow()
        val atFlush = frames.toList()
        advanceTimeBy(60_000)
        runCurrent()

        // Then both went at once, once
        assertEquals(listOf(Frame(0, CONVERSATION, PEER, listOf("a")), Frame(0, CONVERSATION, OTHER_PEER, listOf("b"))), atFlush)
        assertEquals(atFlush, frames.toList())
    }

    @Test
    fun `should return from flushNow only after a send already under way has been handed to the repository`() = runTest {
        // Given a hold that ended, and a repository that takes 100 ms over its frame (it reads the conversation first)
        val batcher = batcher(FixedHold { from, _ -> from })
        whenever(messages.sendDeliveredReceipt(any(), any(), any())).doSuspendableAnswer { invocation ->
            delay(100)
            frames += Frame(currentTime, invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument<List<String>>(2))
            Unit
        }
        batcher.enqueue(CONVERSATION, PEER, "a")
        advanceTimeBy(2_000)
        runCurrent()
        assertTrue("The send is under way", frames.isEmpty())

        // When a flush comes in the middle of it: the map is empty, but the id is not out yet
        val flush = async { batcher.flushNow() }
        runCurrent()

        // Then the flush waits for that frame
        assertFalse(flush.isCompleted)
        advanceTimeBy(100)
        runCurrent()
        assertTrue(flush.isCompleted)
        assertEquals(listOf(Frame(2_100, CONVERSATION, PEER, listOf("a"))), frames.toList())
    }

    @Test
    fun `should hold a receipt for less than a whistle link stays up with nothing moving on it`() {
        // A polled link closes after LINK_IDLE_CLOSE_MS of quiet; the receipt of the message it just delivered must be out before
        assertTrue(DeliveredReceiptBatcher.MAX_HOLD_MS < AppConstants.Whistle.LINK_IDLE_CLOSE_MS)
    }

    @Test
    fun `should flush when the app leaves the foreground`() = runTest {
        // Given a receipt owed, and the app watched since the first one
        val batcher = batcher(FixedHold { _, until -> until - 1 })
        batcher.enqueue(CONVERSATION, PEER, "a")
        runCurrent()

        // When the app goes to the background
        advanceTimeBy(500)
        stops.emit(Unit)
        runCurrent()

        // Then the receipt went at once, 500 ms in, not after its 8 s
        assertEquals(listOf(Frame(500, CONVERSATION, PEER, listOf("a"))), frames.toList())
    }

    @Test
    fun `should flush at every stop, not only the first`() = runTest {
        // Given
        val batcher = batcher(FixedHold { _, until -> until - 1 })
        batcher.enqueue(CONVERSATION, PEER, "a")
        runCurrent()
        stops.emit(Unit)
        runCurrent()

        // When a later visit ends too
        advanceTimeBy(30_000)
        batcher.enqueue(CONVERSATION, PEER, "b")
        stops.emit(Unit)
        runCurrent()

        // Then
        assertEquals(listOf(listOf("a"), listOf("b")), frames.map { it.ids })
    }

    @Test
    fun `should not let a hold that a flush ended send a newer hold of the same pair early`() = runTest {
        // Given a hold of 2 s that a flush ends at 500 ms
        val batcher = batcher(FixedHold { from, _ -> from })
        batcher.enqueue(CONVERSATION, PEER, "a")
        advanceTimeBy(500)
        batcher.flushNow()

        // When the same pair owes another receipt at 600 ms, and the first hold's end passes
        advanceTimeBy(100)
        batcher.enqueue(CONVERSATION, PEER, "b")
        advanceTimeBy(1_400)
        runCurrent()
        val atFirstHoldsEnd = frames.toList()
        advanceTimeBy(600)
        runCurrent()

        // Then the newer hold ran its own 2 s: 600 + 2 000
        assertEquals(listOf(Frame(500, CONVERSATION, PEER, listOf("a"))), atFirstHoldsEnd)
        assertEquals(listOf(Frame(500, CONVERSATION, PEER, listOf("a")), Frame(2_600, CONVERSATION, PEER, listOf("b"))), frames.toList())
    }

    @Test
    fun `should not lose or repeat any id when receipts and flushes race on many threads`() = runTest {
        // Given 8 threads queueing 500 ids each, to 4 conversations, while another flushes over and over
        val batcher = batcher()

        // When
        withContext(Dispatchers.Default) {
            val workers = (0 until 8).map { worker ->
                async { repeat(500) { batcher.enqueue("conversation-${it % 4}", PEER, "w$worker-$it") } }
            }
            val flusher = async { repeat(50) { batcher.flushNow() } }
            workers.awaitAll()
            flusher.await()
        }
        batcher.flushNow()

        // Then every id went out exactly once, in frames of at most 64
        val sent = frames.flatMap { it.ids }
        assertEquals(8 * 500, sent.size)
        assertEquals(8 * 500, sent.toSet().size)
        assertTrue("a frame over 64 ids", frames.all { it.ids.size <= 64 })
    }

    // failures

    @Test
    fun `should send the other receipts when the repository throws for one`() = runTest {
        // Given a repository that fails for the first sender, with text that names its DID
        val batcher = batcher()
        failure = IllegalStateException("socket gone for $PEER")
        failureFor = PEER
        batcher.enqueue(CONVERSATION, PEER, "a")
        batcher.enqueue(CONVERSATION, OTHER_PEER, "b")

        // When
        runCurrent()
        batcher.flushNow()

        // Then the failure is dropped like a failed receipt always was, and the rest is sent
        assertEquals(listOf(OTHER_PEER), frames.map { it.senderDid })
    }

    @Test
    fun `should let the caller's cancellation out of a flush`() = runTest {
        // Given a repository that is cancelled mid-send
        val batcher = batcher()
        failure = CancellationException("caller cancelled")
        batcher.enqueue(CONVERSATION, PEER, "a")

        // When
        runCurrent()
        val outcome = runCatching { batcher.flushNow() }.exceptionOrNull()

        // Then
        assertTrue("a cancellation, not an error: $outcome", outcome is CancellationException)
    }

    @Test
    fun `should send a receipt queued after a cancelled flush on its own hold`() = runTest {
        // Given a flush its caller cancelled
        val batcher = batcher(FixedHold { from, _ -> from })
        failure = CancellationException("cancelled")
        batcher.enqueue(CONVERSATION, PEER, "a")
        runCurrent()
        runCatching { batcher.flushNow() }
        failure = null

        // When a later receipt is queued
        batcher.enqueue(CONVERSATION, PEER, "b")
        advanceTimeBy(2_000)
        runCurrent()

        // Then it goes out on its own hold
        assertEquals(listOf(listOf("b")), frames.map { it.ids })
    }

    // the app lock

    @Test
    fun `should drop what is owed and stop its timers at the app lock`() = runTest {
        // Given receipts owed to two senders
        val batcher = batcher(FixedHold { from, _ -> from })
        batcher.enqueue(CONVERSATION, PEER, "a")
        batcher.enqueue(CONVERSATION, OTHER_PEER, "b")

        // When the lock fires, and the holds would have ended
        batcher.onLocked()
        advanceTimeBy(10_000)
        runCurrent()
        batcher.flushNow()

        // Then nothing is sent behind the login screen
        assertEquals(emptyList<Frame>(), frames.toList())
    }

    @Test
    fun `should send receipts queued after the lock, in the next session`() = runTest {
        // Given a lock that emptied the queue
        val batcher = batcher(FixedHold { from, _ -> from })
        batcher.enqueue(CONVERSATION, PEER, "old")
        batcher.onLocked()

        // When the next session queues one
        batcher.enqueue(CONVERSATION, PEER, "new")
        advanceTimeBy(2_000)
        runCurrent()

        // Then only the new one is sent
        assertEquals(listOf(listOf("new")), frames.map { it.ids })
    }

    @Test
    fun `should print no DID from the key of a pair`() {
        // The key holds a DID, and a data class prints its fields: this one prints none
        val key = DeliveredReceiptBatcher::class.java.declaredClasses.single { it.simpleName == "Key" }
            .declaredConstructors.single().apply { isAccessible = true }
            .newInstance(CONVERSATION, PEER)
        assertEquals("Key(redacted)", key.toString())
    }
}
