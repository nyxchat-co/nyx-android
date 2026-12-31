package com.nyx.nyxchat.domain.chat.usecase

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.chat.PinDuration
import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.model.PinnedMessage
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.repository.FlushCause
import com.nyx.nyxchat.domain.repository.MessagePinRepository
import com.nyx.nyxchat.domain.storage.StorageClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** The pins of a chat that have not ended, newest first, dropping each one as its end passes. */
@Singleton
class ObservePinsUseCase @Inject constructor(
    private val repository: MessagePinRepository,
    private val clock: StorageClock,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    operator fun invoke(conversationId: String): Flow<List<PinnedMessage>> = repository.observePins(conversationId).transformLatest { pins ->
        var active = pins
        while (true) {
            val now = clock.nowMillis()
            active = active.filter { it.until == 0L || it.until > now }
            emit(active)
            val nextEnd = active.filter { it.until != 0L }.minOfOrNull { it.until } ?: return@transformLatest
            delay(nextEnd - now)
        }
    }.distinctUntilChanged()
}

/**
 * Pins a message for a [PinDuration], or unpins it: the pin is stored and queued for the other
 * side in one transaction, then the control outbox is flushed in the application scope, so leaving
 * the chat right after the tap does not cancel the send.
 */
@Singleton
class SetPinUseCase @Inject constructor(
    private val repository: ControlOutboxRepository,
    private val flush: FlushControlOutboxUseCase,
    @ApplicationScope private val scope: CoroutineScope,
) {

    /** @return whether the pin changed. */
    suspend operator fun invoke(messageId: String, duration: PinDuration?): Boolean {
        val changed = repository.setPin(messageId, duration)
        if (changed) scope.launch { flush(FlushCause.Message(messageId)) }
        return changed
    }
}
