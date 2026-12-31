package com.nyx.nyxchat.domain.control.usecase

import com.nyx.nyxchat.domain.NoParamsSyncUseCase
import com.nyx.nyxchat.domain.SyncUseCase
import com.nyx.nyxchat.domain.repository.DefaultChatTimerRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

/** The lifetime Settings shows for new chats, in seconds; 0 for off. */
@Singleton
class GetDefaultChatTimerUseCase @Inject constructor(
    private val repository: DefaultChatTimerRepository,
) : NoParamsSyncUseCase<Int> {
    override operator fun invoke(): Int = repository.secs()
}

/** Chooses the lifetime new chats start with, in seconds; 0 for off. */
@Singleton
class SetDefaultChatTimerUseCase @Inject constructor(
    private val repository: DefaultChatTimerRepository,
) : SyncUseCase<Int, Unit> {
    override operator fun invoke(params: Int) = repository.setSecs(params)
}

/**
 * Gives a chat that just came to exist, and has no timer revision yet, the default timer, through the same change and frame as
 * the chat's own timer choice. Never throws but for cancellation: the chat is already made, and
 * a refused default must not turn that into a failure.
 */
@Singleton
class ApplyDefaultChatTimerUseCase @Inject constructor(
    private val repository: DefaultChatTimerRepository,
    private val setChatTimer: SetChatTimerUseCase,
    private val messageRepository: MessageRepository,
) {
    suspend operator fun invoke(conversationId: String, byPerson: Boolean = true) {
        val secs = repository.secs()
        if (secs == 0) return
        try {
            // A chat whose timer anyone has set, this default before included, is not new
            if ((messageRepository.getConversationById(conversationId)?.disappearRev ?: 1) > 0) return
            setChatTimer(conversationId, secs, byPerson)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("DefaultChatTimer", "Default timer not applied: ${e.javaClass.simpleName}")
        }
    }
}
