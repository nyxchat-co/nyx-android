package com.nyx.nyxchat.domain.conversation.usecase

import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.sync.SentSync
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/**
 * Mutes a conversation until a given time, or unmutes it.
 *
 * Muting is a notification preference: messages still arrive and still increment the
 * conversation's own unread counter, they are just left out of the app-wide unread badge. A mute
 * ends by itself at its time, with nothing written then. On a connection that lists `push/1`, the
 * repository also re-advertises our DID in the conversation without the `message` wake type while
 * it is muted with no end (`docs/protocols/push.md`, "Advertise attributes and hints").
 */
class SetConversationMutedUseCase @Inject constructor(
    private val messageRepository: MessageRepository,
    private val sync: SentSync = SentSync.None,
) {
    /**
     * Outcome of the update. [Error.errorType] names the failure for the log: the failure's type
     * (`BlankConversationId` for a blank id), never its text, which can quote ids or DIDs. The UI
     * renders its own localized copy.
     */
    sealed class Result {
        data class Success(val mutedUntil: Long?) : Result()

        data class Error(val errorType: String) : Result()
    }

    suspend operator fun invoke(conversationId: String, mutedUntil: Long?): Result {
        if (conversationId.isBlank()) {
            return Result.Error(BLANK_CONVERSATION_ID)
        }

        return try {
            messageRepository.setConversationMuted(conversationId, mutedUntil)
            sync.conversationsChanged(listOf(conversationId))
            Result.Success(mutedUntil)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.Error(e.javaClass.simpleName)
        }
    }

    private companion object {
        const val BLANK_CONVERSATION_ID = "BlankConversationId"
    }
}
