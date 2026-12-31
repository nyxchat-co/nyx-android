package com.nyx.nyxchat.domain.control.usecase

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.repository.FlushCause
import com.nyx.nyxchat.domain.repository.TimerChange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sets a chat's disappearing-messages lifetime and sends it to the other side: the change is
 * stored with its system line and queued in one transaction, then the outbox is flushed, so a
 * device that is offline keeps the frame owed until it can go. The flush runs in the application
 * scope: leaving the chat right after the choice does not cancel the send.
 */
@Singleton
class SetChatTimerUseCase @Inject constructor(
    private val repository: ControlOutboxRepository,
    private val flush: FlushControlOutboxUseCase,
    @ApplicationScope private val scope: CoroutineScope,
) {

    /** [byPerson] false for a timer the app sets by itself, which dials nothing and waits for its chat's next frame or link. */
    suspend operator fun invoke(conversationId: String, secs: Int, byPerson: Boolean = true): TimerChange {
        val change = repository.setChatTimer(conversationId, secs)
        if (change == TimerChange.CHANGED) scope.launch { flush(FlushCause.Chat(conversationId).takeIf { byPerson }) }
        return change
    }
}
