package com.nyx.nyxchat.domain.control.handler

import com.nyx.nyxchat.domain.control.ControlFrameSender
import com.nyx.nyxchat.domain.control.InboundSync
import com.nyx.nyxchat.domain.control.MessageEditCodec
import com.nyx.nyxchat.domain.control.resolveFor
import com.nyx.nyxchat.domain.repository.ControlOutcome
import com.nyx.nyxchat.domain.repository.MessageControlRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Applies a `message-edit` frame (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"): the author of a message
 * replaces its text and link preview.
 *
 * The target is the message stored under the proven sender and the frame's `id`, so only the
 * author can edit; it has to be in the conversation the sender resolves to, not deleted, not
 * view-once and within the limit of its type. The edit applies when its counter is greater than
 * the row's last, and changes the text, the preview, the quotes of the row and the "edited" mark
 * only: not the status, the time, the unread state or the lifetime. A target that is not stored yet
 * is parked and applied when it arrives, and a tombstoned one is left alone
 * ([MessageControlRepository.applyEdit]). The handler does database work only: no notification,
 * hint, receipt, unread or conversation-timestamp change.
 */
@Singleton
class IncomingMessageEditHandler @Inject constructor(
    private val sender: ControlFrameSender,
    private val repository: MessageControlRepository,
) {

    suspend fun handleMessage(message: String) {
        try {
            val json = JSONObject(message)
            if (json.optString(FIELD_TYPE, "") != MessageEditCodec.TYPE_MESSAGE_EDIT) return

            val from = json.optString(FIELD_FROM, "")
            if (from.isBlank()) return
            val body = json.opt(FIELD_BODY) as? JSONObject
            val frame = MessageEditCodec.parse(body)
            if (body == null || frame == null) {
                Logger.d(TAG, "Unreadable message-edit dropped")
                return
            }
            val resolved = sender.resolveFor(from, InboundSync.conversationOf(json))
            if (resolved == null) {
                Logger.d(TAG, "Message-edit from a sender no conversation takes it from ignored")
                return
            }
            val outcome: ControlOutcome = repository.applyEdit(resolved.conversation.id, from, frame, body.toString())
            Logger.d(TAG, "Message-edit ${outcome.name.lowercase()}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: JSONException) {
            Logger.d(TAG, "Unreadable message-edit ignored")
        } catch (e: Exception) {
            // The type only. Rethrown: the journal keeps the frame PENDING and sends no ACK, so it is handled again.
            Logger.e(TAG, "Exception while handling a message-edit: ${e.javaClass.simpleName}")
            throw e
        }
    }

    private companion object {
        const val TAG = "MESSAGE_EDIT_FLOW"
        const val FIELD_TYPE = "type"
        const val FIELD_FROM = "from"
        const val FIELD_BODY = "body"
    }
}
