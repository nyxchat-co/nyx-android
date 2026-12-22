package com.nyx.nyxchat.domain.attachment.usecase

import com.nyx.nyxchat.domain.attachment.model.ConversationMediaItem
import com.nyx.nyxchat.domain.attachment.model.ConversationMediaPage
import com.nyx.nyxchat.domain.attachment.model.LinkMessage
import com.nyx.nyxchat.domain.attachment.repository.ConversationMediaRepository
import com.nyx.nyxchat.domain.storage.StorageClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The three tabs of a conversation's media screen: Media (pictures and videos), Links and Files,
 * each a window of the newest rows that grows with the latest value of its `limit`.
 *
 * A message with a time (a disappearing message) leaves the lists when its time runs out, while
 * the screen is open: the window is read again at the earliest `expires_at` in it, whether or not
 * the sweep has deleted the row by then. The wait is made of slices of at most [WAKE_SLICE_MS]
 * against the wall clock, so a phone that slept through the time catches up within a slice of waking.
 *
 * Nothing here reaches the network: the rows come from the database, and a link is only text.
 */
@Singleton
class ObserveConversationMediaUseCase @Inject constructor(
    private val repository: ConversationMediaRepository,
    private val clock: StorageClock,
) {

    /** The pictures and videos of [conversationId], newest first, [limit] of them. */
    fun media(conversationId: String, limit: Flow<Int>): Flow<ConversationMediaPage<ConversationMediaItem>> = windowed(limit, { it.expiresAt }) { now, size -> repository.observeMedia(conversationId, now, size) }

    /** The files of [conversationId], newest first, [limit] of them. */
    fun files(conversationId: String, limit: Flow<Int>): Flow<ConversationMediaPage<ConversationMediaItem>> = windowed(limit, { it.expiresAt }) { now, size -> repository.observeFiles(conversationId, now, size) }

    /** The newest [limit] messages of [conversationId] whose text may hold a link. */
    fun linkMessages(conversationId: String, limit: Flow<Int>): Flow<ConversationMediaPage<LinkMessage>> = windowed(limit, { it.expiresAt }) { now, size -> repository.observeLinkMessages(conversationId, now, size) }

    /**
     * [read] at the wall clock and the latest window size, read again whenever either moves. The
     * clock moves to the earliest time [expiresAt] names in the page last read, once it has come.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> windowed(
        limit: Flow<Int>,
        expiresAt: (T) -> Long?,
        read: (now: Long, size: Int) -> Flow<ConversationMediaPage<T>>,
    ): Flow<ConversationMediaPage<T>> = channelFlow {
        val now = MutableStateFlow(clock.nowMillis())
        var wake: Job? = null
        try {
            combine(now, limit.distinctUntilChanged()) { at, size -> at to size }
                .flatMapLatest { (at, size) -> read(at, size) }
                .collect { page ->
                    send(page)
                    wake?.cancel()
                    wake = page.items.mapNotNull(expiresAt).minOrNull()?.let { next ->
                        launch {
                            waitUntil(next)
                            now.value = clock.nowMillis()
                        }
                    }
                }
        } finally {
            wake?.cancel()
        }
    }

    /** Returns once the wall clock reaches [time], in slices so a sleep that stopped the timer is caught up. */
    private suspend fun waitUntil(time: Long) {
        while (true) {
            val remaining = time - clock.nowMillis()
            if (remaining <= 0) return
            delay(minOf(remaining, WAKE_SLICE_MS))
        }
    }

    companion object {
        /** The longest single wait before the wall clock is read again. */
        const val WAKE_SLICE_MS = 30_000L
    }
}
