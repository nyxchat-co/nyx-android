package com.nyx.nyxchat.domain.attachment.usecase

import com.nyx.nyxchat.domain.attachment.model.Attachment
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.ConversationMediaItem
import com.nyx.nyxchat.domain.attachment.model.ConversationMediaPage
import com.nyx.nyxchat.domain.attachment.model.LinkMessage
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.attachment.repository.ConversationMediaRepository
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.storage.StorageClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The lists of the media screen follow the clock while the screen is open: a message with a time
 * leaves them the moment its time runs out, whether or not the sweep has deleted it, and the wait
 * is not one long sleep. Run on virtual time, with a clock that can jump as a phone's does in sleep.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ObserveConversationMediaUseCaseTest {

    private val repository = FakeRepository()

    private fun TestScope.useCase(clock: JumpingClock = JumpingClock(this)) = ObserveConversationMediaUseCase(repository, clock)

    @Test
    fun `should drop an item at the instant its message's time runs out, and not before`() = runTest {
        // Given
        repository.items.value = listOf(item("keeps"), item("goes", expiresAt = START + 5_000))
        val pages = mutableListOf<List<String>>()
        backgroundScope.launch { useCase().media(CONVERSATION, MutableStateFlow(10)).collect { pages += it.items.map { item -> item.attachment.id } } }
        runCurrent()
        assertEquals(listOf(listOf("keeps", "goes")), pages)

        // When
        advanceTimeBy(4_999)
        runCurrent()

        // Then: still there a millisecond early
        assertEquals(1, pages.size)

        // When
        advanceTimeBy(1)
        runCurrent()

        // Then
        assertEquals(listOf("keeps", "goes"), pages.first())
        assertEquals(listOf("keeps"), pages.last())
    }

    @Test
    fun `should follow the earliest time in the window, one after another`() = runTest {
        // Given
        repository.items.value = listOf(item("late", expiresAt = START + 9_000), item("early", expiresAt = START + 3_000))
        val last = mutableListOf<String>()
        backgroundScope.launch {
            useCase().media(CONVERSATION, MutableStateFlow(10)).collect { page ->
                last.clear()
                last += page.items.map { it.attachment.id }
            }
        }

        // When / Then
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals(listOf("late"), last)
        advanceTimeBy(5_999)
        runCurrent()
        assertEquals(listOf("late"), last)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(emptyList<String>(), last)
    }

    @Test
    fun `should catch up within a slice of a clock that jumped while the phone slept`() = runTest {
        // Given: two minutes to go, and a wall clock that is 10 s in when the phone wakes 200 s later
        val clock = JumpingClock(this)
        repository.items.value = listOf(item("goes", expiresAt = START + 120_000))
        var shown = listOf("goes")
        backgroundScope.launch { useCase(clock).media(CONVERSATION, MutableStateFlow(10)).collect { page -> shown = page.items.map { it.attachment.id } } }
        advanceTimeBy(10_000)
        runCurrent()
        clock.jump = 200_000

        // When: no more than a slice later
        advanceTimeBy(ObserveConversationMediaUseCase.WAKE_SLICE_MS)
        runCurrent()

        // Then: gone, though virtual time is far short of the two minutes
        assertEquals(emptyList<String>(), shown)
    }

    @Test
    fun `should read nothing again while no item has a time`() = runTest {
        // Given
        repository.items.value = listOf(item("a"), item("b"))
        backgroundScope.launch { useCase().media(CONVERSATION, MutableStateFlow(10)).collect { } }
        runCurrent()

        // When
        advanceTimeBy(3_600_000)
        runCurrent()

        // Then
        assertEquals(1, repository.reads)
    }

    @Test
    fun `should stop waiting for a time once nobody collects`() = runTest {
        // Given
        repository.items.value = listOf(item("goes", expiresAt = START + 5_000))
        val job = backgroundScope.launch { useCase().media(CONVERSATION, MutableStateFlow(10)).collect { } }
        runCurrent()
        job.cancel()
        runCurrent()

        // When
        advanceTimeBy(60_000)
        runCurrent()

        // Then
        assertEquals(1, repository.reads)
    }

    @Test
    fun `should read again with the window the screen grew to`() = runTest {
        // Given
        repository.items.value = (1..5).map { item("i$it") }
        val limit = MutableStateFlow(2)
        val sizes = mutableListOf<Int>()
        backgroundScope.launch { useCase().media(CONVERSATION, limit).collect { sizes += it.items.size } }
        runCurrent()

        // When
        limit.value = 4
        runCurrent()

        // Then
        assertEquals(listOf(2, 4), sizes)
    }

    @Test
    fun `should ask the repository for the conversation and the clock's now, per tab`() = runTest {
        // Given
        val clock = JumpingClock(this)
        val useCase = useCase(clock)
        repository.items.value = listOf(item("a"))

        // When
        backgroundScope.launch { useCase.media("c1", MutableStateFlow(7)).collect { } }
        backgroundScope.launch { useCase.files("c2", MutableStateFlow(8)).collect { } }
        backgroundScope.launch { useCase.linkMessages("c3", MutableStateFlow(9)).collect { } }
        runCurrent()

        // Then
        assertEquals(listOf("media:c1:$START:7", "files:c2:$START:8", "links:c3:$START:9"), repository.requests)
    }

    @Test
    fun `should let a link message expire as an item does`() = runTest {
        // Given
        repository.links.value = listOf(LinkMessage("m", "https://example.com", timestamp = 1, expiresAt = START + 1_000))
        val shown = mutableListOf<Int>()
        backgroundScope.launch { useCase().linkMessages(CONVERSATION, MutableStateFlow(10)).collect { shown += it.items.size } }
        runCurrent()

        // When
        advanceTimeBy(1_000)
        runCurrent()

        // Then
        assertEquals(listOf(1, 0), shown)
    }

    private fun item(id: String, expiresAt: Long? = null) = ConversationMediaItem(
        attachment = Attachment(
            id = id,
            index = 0,
            kind = AttachmentKind.IMAGE,
            mediaType = "image/jpeg",
            sniffedType = null,
            filename = null,
            size = 1,
            width = null,
            height = null,
            durationMs = null,
            transferState = TransferState.AVAILABLE,
            transferredBytes = 0,
            peerFetchState = null,
        ),
        messageId = "m-$id",
        senderId = "did:key:zAna",
        messageStatus = MessageStatus.SENT,
        timestamp = 1,
        expiresAt = expiresAt,
    )

    /** The wall clock: [START] plus the virtual time spent, plus a [jump] that a phone's sleep adds. */
    private class JumpingClock(private val scope: TestScope) : StorageClock {
        var jump = 0L

        override fun nowMillis(): Long = START + scope.testScheduler.currentTime + jump
    }

    /** Lists that filter by `now` as the database does and count their reads. */
    private class FakeRepository : ConversationMediaRepository {
        val items = MutableStateFlow<List<ConversationMediaItem>>(emptyList())
        val links = MutableStateFlow<List<LinkMessage>>(emptyList())
        var reads = 0
        val requests = mutableListOf<String>()

        private fun page(kind: String, conversationId: String, now: Long, limit: Int): Flow<ConversationMediaPage<ConversationMediaItem>> {
            reads++
            requests += "$kind:$conversationId:$now:$limit"
            return items.map { rows ->
                val listed = rows.filter { it.expiresAt == null || it.expiresAt > now }
                ConversationMediaPage(listed.take(limit), hasMore = listed.size > limit)
            }
        }

        override fun observeMedia(conversationId: String, now: Long, limit: Int) = page("media", conversationId, now, limit)

        override fun observeFiles(conversationId: String, now: Long, limit: Int) = page("files", conversationId, now, limit)

        override fun observeLinkMessages(conversationId: String, now: Long, limit: Int): Flow<ConversationMediaPage<LinkMessage>> {
            reads++
            requests += "links:$conversationId:$now:$limit"
            return links.map { rows ->
                val listed = rows.filter { it.expiresAt == null || it.expiresAt > now }
                ConversationMediaPage(listed.take(limit), hasMore = listed.size > limit)
            }
        }
    }

    private companion object {
        const val CONVERSATION = "conversation-1"
        const val START = 1_700_000_000_000L
    }
}
