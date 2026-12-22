package com.nyx.nyxchat.domain.chat.usecase

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** What a chat's composer holds: the text and the id of the message it replies to. */
data class ChatDraft(val text: String?, val replyToId: String?)

/**
 * Stores a chat's draft in the encrypted database. The writes run in the application scope, one at
 * a time in the order they were asked, so a chat that closes right after the last keystroke still
 * saves it and an older draft never lands after a newer one.
 */
@Singleton
class SaveDraftUseCase @Inject constructor(
    private val messageRepository: MessageRepository,
    @ApplicationScope scope: CoroutineScope,
) {
    private val queue = Channel<Pair<String, ChatDraft>>(Channel.UNLIMITED)

    init {
        scope.launch {
            for ((conversationId, draft) in queue) {
                try {
                    messageRepository.setConversationDraft(conversationId, draft.text, draft.replyToId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w("SaveDraft", "Draft not stored: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    operator fun invoke(conversationId: String, draft: ChatDraft) {
        queue.trySend(conversationId to draft)
    }
}
