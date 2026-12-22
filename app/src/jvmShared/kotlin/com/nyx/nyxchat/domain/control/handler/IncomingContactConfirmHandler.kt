package com.nyx.nyxchat.domain.control.handler

import com.nyx.nyxchat.domain.control.ContactConfirmCodec
import com.nyx.nyxchat.domain.control.ControlFrameSender
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.repository.ContactVerificationRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Applies a `contact-confirm` frame (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"): the one
 * that scanned a code tells the one that displayed it that it read the code in person, which verifies
 * the chat the frame arrives in.
 *
 * The frame is for a direct chat only, from the chat's own pinned peer: the sender is proven, and
 * [ControlFrameSender] resolves it to a direct conversation. A group member, a whistle and an
 * unknown DID change nothing. The proof is checked against the codes this device still shows in
 * [ContactVerificationRepository.applyContactConfirm]; with no code to answer (a replay, a wrong
 * nonce) nothing changes. The handler does one database transaction and nothing else: no
 * notification, receipt, unread or conversation-timestamp change.
 */
@Singleton
class IncomingContactConfirmHandler @Inject constructor(
    private val sender: ControlFrameSender,
    private val repository: ContactVerificationRepository,
) {

    suspend fun handleMessage(message: String) {
        try {
            val json = JSONObject(message)
            if (json.optString(FIELD_TYPE, "") != ContactConfirmCodec.TYPE_CONTACT_CONFIRM) return

            val from = json.optString(FIELD_FROM, "")
            if (from.isBlank()) return
            val proof = ContactConfirmCodec.parse(json.opt(FIELD_BODY) as? JSONObject)
            if (proof == null) {
                Logger.d(TAG, "Unreadable contact-confirm dropped")
                return
            }
            val resolved = sender.resolve(from)
            if (resolved == null || resolved.conversation.type != ConversationType.DIRECT) {
                Logger.d(TAG, "Contact-confirm from a sender that is not a direct chat's peer ignored")
                return
            }
            val applied = repository.applyContactConfirm(resolved.conversation.id, from, resolved.ourDid, proof)
            Logger.d(TAG, "Contact-confirm ${if (applied) "verified a contact" else "matched no code"}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: JSONException) {
            Logger.d(TAG, "Unreadable contact-confirm ignored")
        } catch (e: Exception) {
            // The type only. Rethrown: the journal keeps the frame PENDING and sends no ACK, so it is handled again.
            Logger.e(TAG, "Exception while handling a contact-confirm: ${e.javaClass.simpleName}")
            throw e
        }
    }

    private companion object {
        const val TAG = "CONTACT_CONFIRM_FLOW"
        const val FIELD_TYPE = "type"
        const val FIELD_FROM = "from"
        const val FIELD_BODY = "body"
    }
}
