package com.nyx.nyxchat.domain.control.handler

import com.nyx.nyxchat.domain.control.ControlFrameSender
import com.nyx.nyxchat.domain.control.InboundSync
import com.nyx.nyxchat.domain.control.PinCodec
import com.nyx.nyxchat.domain.control.resolveFor
import com.nyx.nyxchat.domain.repository.MessageControlRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Applies a `pin` frame (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"): the proven sender is the one who pins
 * or unpins, and the frame with the greater counter wins per message. The target is the message
 * stored under the frame's `from` and `id`, in the conversation the sender resolves to; one that is
 * not stored yet is parked and applied when it arrives, and a tombstoned one is left alone
 * ([MessageControlRepository.applyPin]). A pin raises no notification, hint, receipt or unread count.
 */
@Singleton
class IncomingPinHandler @Inject constructor(
    private val sender: ControlFrameSender,
    private val repository: MessageControlRepository,
) {

    suspend fun handleMessage(message: String) {
        try {
            val json = JSONObject(message)
            if (json.optString(FIELD_TYPE, "") != PinCodec.TYPE_PIN) return

            val from = json.optString(FIELD_FROM, "")
            if (from.isBlank()) return
            val body = json.opt(FIELD_BODY) as? JSONObject
            val frame = PinCodec.parse(body)
            if (body == null || frame == null) {
                Logger.d(TAG, "Unreadable pin dropped")
                return
            }
            val resolved = sender.resolveFor(from, InboundSync.conversationOf(json))
            if (resolved == null) {
                Logger.d(TAG, "Pin from a sender no conversation takes it from ignored")
                return
            }
            val outcome = repository.applyPin(resolved.conversation.id, from, frame, body.toString())
            Logger.d(TAG, "Pin ${outcome.name.lowercase()}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: JSONException) {
            Logger.d(TAG, "Unreadable pin ignored")
        } catch (e: Exception) {
            // The type only. Rethrown: the journal keeps the frame PENDING and sends no ACK, so it is handled again.
            Logger.e(TAG, "Exception while handling a pin: ${e.javaClass.simpleName}")
            throw e
        }
    }

    private companion object {
        const val TAG = "PIN_FLOW"
        const val FIELD_TYPE = "type"
        const val FIELD_FROM = "from"
        const val FIELD_BODY = "body"
    }
}
