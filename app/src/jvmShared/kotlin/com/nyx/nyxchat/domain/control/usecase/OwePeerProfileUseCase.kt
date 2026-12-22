package com.nyx.nyxchat.domain.control.usecase

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sends our current name to the peer of the direct chat [conversationId] when the chat goes active
 * ([handshake]: at once) or is unblocked (behind the next frame to the peer), since a code the peer scanned may be older than the last rename, and a block
 * drops what we send. Never throws but for cancellation: the chat is already in the state it was
 * asked to reach.
 */
@Singleton
class OwePeerProfileUseCase @Inject constructor(
    private val controlOutbox: ControlOutboxRepository,
    private val flush: FlushControlOutboxUseCase,
    @ApplicationScope private val scope: CoroutineScope,
) {
    suspend operator fun invoke(conversationId: String, handshake: Boolean) {
        try {
            controlOutbox.owePeerProfile(conversationId, handshake)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("PROFILE_FLOW", "Our name was not owed to the chat: ${e.javaClass.simpleName}")
            return
        }
        scope.launch { flush() }
    }
}
