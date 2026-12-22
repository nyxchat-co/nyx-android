package com.nyx.nyxchat.domain.control.handler

import com.nyx.nyxchat.domain.control.ContactMergeCodec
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
 * Applies a `contact-merge` frame (`docs/protocols/whistles.md`, "Contact verification"): the old chat it
 * arrives in folds in the new chat it names, once its proof is the old chat's own.
 *
 * The frame is for a direct chat only, from the chat's own pinned peer: the sender is proven, and
 * [ControlFrameSender] resolves it to a direct conversation. A group member, a whistle and an
 * unknown DID change nothing. The handler does one database transaction and nothing else: no
 * notification, receipt, unread or conversation-timestamp change.
 */
@Singleton
class IncomingContactMergeHandler @Inject constructor(
    private val sender: ControlFrameSender,
    private val repository: ContactVerificationRepository,
) {

    suspend fun handleMessage(message: String) {
        try {
            val json = JSONObject(message)
            if (json.optString(FIELD_TYPE, "") != ContactMergeCodec.TYPE_CONTACT_MERGE) return

            val from = json.optString(FIELD_FROM, "")
            if (from.isBlank()) return
            val merge = ContactMergeCodec.parse(json.opt(FIELD_BODY) as? JSONObject)
            if (merge == null) {
                Logger.d(TAG, "Unreadable contact-merge dropped")
                return
            }
            val resolved = sender.resolve(from)
            if (resolved == null || resolved.conversation.type != ConversationType.DIRECT) {
                Logger.d(TAG, "Contact-merge from a sender that is not a direct chat's peer ignored")
                return
            }
            val applied = repository.applyContactMerge(resolved.conversation.id, from, resolved.ourDid, merge)
            Logger.d(TAG, "Contact-merge ${if (applied) "folded a chat" else "folded nothing"}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: JSONException) {
            Logger.d(TAG, "Unreadable contact-merge ignored")
        } catch (e: Exception) {
            // The type only. Rethrown: the journal keeps the frame PENDING and sends no ACK, so it is handled again.
            Logger.e(TAG, "Exception while handling a contact-merge: ${e.javaClass.simpleName}")
            throw e
        }
    }

    private companion object {
        const val TAG = "CONTACT_MERGE_FLOW"
        const val FIELD_TYPE = "type"
        const val FIELD_FROM = "from"
        const val FIELD_BODY = "body"
    }
}
