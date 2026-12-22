package com.nyx.nyxchat.domain.control.handler

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.control.ChatDeleteCodec
import com.nyx.nyxchat.domain.control.ControlFrameSender
import com.nyx.nyxchat.domain.control.InboundSync
import com.nyx.nyxchat.domain.control.resolveFor
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.repository.MessageDeletionRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Applies a `chat-delete` frame: the peer of a direct chat asks this device to delete the chat.
 *
 * The frame names no conversation. The proven sender resolves to the one conversation it is a party
 * of ([ControlFrameSender.resolve]), and only a direct chat is deleted: a group member, a whistle
 * thread, an unknown DID and our own DID change nothing. The chat is deleted silently, as a
 * delete on this phone is, with the blobs of our own messages in it and the notification that
 * announced an unread message of it going after the rows, in the application scope. A chat we blocked
 * is closed instead, history kept, and reads as closed once unblocked. A frame that is replayed finds no conversation and does
 * nothing. A database failure is rethrown, so the inbound journal runs the frame again.
 */
@Singleton
class IncomingChatDeleteHandler @Inject constructor(
    private val sender: ControlFrameSender,
    private val messages: MessageRepository,
    private val deletion: MessageDeletionRepository,
    @ApplicationScope private val scope: CoroutineScope,
) {

    suspend fun handleMessage(message: String) {
        try {
            val json = JSONObject(message)
            if (json.optString(FIELD_TYPE, "") != ChatDeleteCodec.TYPE_CHAT_DELETE) return

            val from = json.optString(FIELD_FROM, "")
            if (from.isBlank()) return
            val ownConversation = InboundSync.conversationOf(json)
            val conversation = sender.resolveFor(from, ownConversation)?.conversation
            if (conversation == null || conversation.type != ConversationType.DIRECT) {
                Logger.d(TAG, "Chat-delete from a sender no direct chat takes it from ignored")
                return
            }
            if (conversation.blocked && ownConversation == null) {
                messages.updateConversationStatus(conversation.id, ConversationStatus.CLOSED)
                return
            }
            // Once started, the rows go with it; the blobs and the notification follow from the app scope,
            // so a slow mediator does not hold the inbound pipeline
            val leftovers = withContext(NonCancellable) {
                val leftovers = deletion.leftoversOf(conversation.id)
                messages.deleteConversation(conversation.id)
                leftovers
            }
            scope.launch { deletion.clearLeftovers(conversation.id, leftovers, withdrawNotifications = true) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: JSONException) {
            Logger.d(TAG, "Unreadable chat-delete ignored")
        } catch (e: Exception) {
            // The type only. Rethrown: the journal keeps the frame PENDING and sends no ACK, so it is handled again.
            Logger.e(TAG, "Exception while handling a chat-delete: ${e.javaClass.simpleName}")
            throw e
        }
    }

    private companion object {
        const val TAG = "CHAT_DELETE_FLOW"
        const val FIELD_TYPE = "type"
        const val FIELD_FROM = "from"
    }
}
