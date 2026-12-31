package com.nyx.nyxchat.domain.chat.usecase

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.LinkPreview
import com.nyx.nyxchat.domain.model.Mention
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageText
import com.nyx.nyxchat.domain.model.ReplyTo
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Parameters for sending a message
 */
data class SendMessageParams(
    val conversationId: String,
    val content: String,
    val senderId: String,
    val replyTo: ReplyTo? = null,
    val linkPreview: LinkPreview? = null,
    val mentions: List<Mention> = emptyList(),
)

/**
 * Use case for sending a new message in a chat
 */
@Singleton
class SendMessageUseCase @Inject constructor(
    private val messageRepository: MessageRepository,
    @ApplicationScope private val scope: CoroutineScope,
) : UseCase<SendMessageParams, Message> {

    /**
     * Send a new text message
     *
     * Every text is held to [MessageText.MAX_CHAT_TEXT_BYTES] as it leaves
     * ([MessageText.isOverChatBudget]), whatever the conversation: a longer one would be packed
     * into frames over the app's frame budget, which the socket write refuses (docs/protocols/attachments.md, "Limits").
     * Checked first and without a lookup.
     *
     * A whistle thread also caps a message at [MessageText.MAX_WHISTLE_TEXT_LENGTH], measured on
     * the body that leaves ([MessageText.wireLength]): the organisation gateway ACKs and drops a
     * longer one with no receipt (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"). The conversation is looked up only
     * for a message past that limit, so an ordinary send costs no extra read.
     *
     * The chat composer already refuses both; these are the checks behind it.
     *
     * The limits above count the text alone: a reply's quote adds at most a 160 code point snippet
     * and a few ids, which the frame budget has the room for. A link preview adds up to 32 KiB of
     * thumbnail, so the repository checks the serialised body and drops the preview, keeping the
     * text, when the whole is over the budget.
     *
     * Once the checks pass, the store and the send run in the application scope, so a chat closed
     * right after Send (Back, the app lock) does not cancel them: a send cancelled mid-way would end
     * `FAILED` for no fault of the message. The caller still awaits the result; if it is cancelled
     * meanwhile, the send goes on without it.
     *
     * @param params SendMessageParams containing conversation ID, content, sender ID and, for a reply, what it quotes
     * @return The created message
     * @throws Exception whatever stopped the message from being stored; once it is stored, a failure
     *   of the send only settles its status
     * @throws AppError.ValidationError for a message over the chat budget, or a whistle message
     *   over its limit, before anything is stored or sent
     */
    override suspend operator fun invoke(params: SendMessageParams): Message {
        val message = messageOf(params)
        return scope.async { messageRepository.sendMessage(message) }.await()
    }

    /** The first half of a send in an act on several chats: the message is stored as on its way, for [send]. */
    suspend fun store(params: SendMessageParams): Message {
        val message = messageOf(params)
        return scope.async { messageRepository.storeForSending(listOf(message)).single() }.await()
    }

    /** Sends a message [store] stored. */
    suspend fun send(messageId: String) {
        scope.async { messageRepository.sendStored(messageId) }.await()
    }

    /** The message [params] ask for, once it passed the limits. */
    private suspend fun messageOf(params: SendMessageParams): Message {
        if (MessageText.isOverChatBudget(params.content)) {
            throw AppError.ValidationError("Message is too long")
        }

        // Looked up only when it matters: for a long text or a message that carries a preview or mentions
        val needsKind = params.linkPreview != null || params.mentions.isNotEmpty() || MessageText.wireLength(params.content) > MessageText.MAX_WHISTLE_TEXT_LENGTH
        val kind = if (needsKind) messageRepository.getConversationById(params.conversationId)?.type else null
        val isWhistle = kind == ConversationType.WHISTLE
        if (isWhistle && MessageText.wireLength(params.content) > MessageText.MAX_WHISTLE_TEXT_LENGTH) {
            throw AppError.ValidationError("Whistle message is too long")
        }

        return Message.createTextMessage(
            conversationId = params.conversationId,
            senderId = params.senderId,
            content = params.content,
        ).copy(replyTo = params.replyTo, linkPreview = params.linkPreview.takeUnless { isWhistle }, mentions = params.mentions.takeIf { kind == ConversationType.GROUP }.orEmpty())
    }
}
