package com.nyx.nyxchat.domain.control.handler

import com.nyx.nyxchat.domain.control.ControlFrameSender
import com.nyx.nyxchat.domain.control.InboundSync
import com.nyx.nyxchat.domain.control.MessageDeleteCodec
import com.nyx.nyxchat.domain.control.resolveFor
import com.nyx.nyxchat.domain.repository.MessageDeletionRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Applies a `message-delete` frame (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"): the author of messages
 * asks this device to remove them.
 *
 * The targets are the messages stored under the proven sender and each id, so only the author can
 * delete, and only in the conversation the sender resolves to: a direct or group chat, never a
 * whistle thread ([ControlFrameSender.resolve] yields none) and never our own DID. Each one is
 * erased in place, and an id not stored yet gets a tombstone, so the message is not stored when it
 * arrives ([MessageDeletionRepository.applyDelete]). A frame that is replayed changes nothing. The
 * handler does database work only: no notification, hint, receipt, unread or conversation-timestamp
 * change.
 */
@Singleton
class IncomingMessageDeleteHandler @Inject constructor(
    private val sender: ControlFrameSender,
    private val repository: MessageDeletionRepository,
) {

    /** @return whether the delete removed a message here. */
    suspend fun handleMessage(message: String): Boolean {
        try {
            val json = JSONObject(message)
            if (json.optString(FIELD_TYPE, "") != MessageDeleteCodec.TYPE_MESSAGE_DELETE) return false

            val from = json.optString(FIELD_FROM, "")
            if (from.isBlank()) return false
            val ids = MessageDeleteCodec.parse(json.opt(FIELD_BODY) as? JSONObject)
            if (ids == null) {
                Logger.d(TAG, "Unreadable message-delete dropped")
                return false
            }
            val resolved = sender.resolveFor(from, InboundSync.conversationOf(json))
            if (resolved == null) {
                Logger.d(TAG, "Message-delete from a sender no conversation takes it from ignored")
                return false
            }
            return repository.applyDelete(resolved.conversation.id, from, ids).erased > 0
        } catch (e: CancellationException) {
            throw e
        } catch (e: JSONException) {
            Logger.d(TAG, "Unreadable message-delete ignored")
        } catch (e: Exception) {
            // The type only. Rethrown: the journal keeps the frame PENDING and sends no ACK, so it is handled again.
            Logger.e(TAG, "Exception while handling a message-delete: ${e.javaClass.simpleName}")
            throw e
        }
        return false
    }

    private companion object {
        const val TAG = "MESSAGE_DELETE_FLOW"
        const val FIELD_TYPE = "type"
        const val FIELD_FROM = "from"
        const val FIELD_BODY = "body"
    }
}
