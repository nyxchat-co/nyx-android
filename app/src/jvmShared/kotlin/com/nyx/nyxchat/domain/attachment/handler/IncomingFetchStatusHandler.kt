package com.nyx.nyxchat.domain.attachment.handler

import com.nyx.nyxchat.domain.attachment.model.PeerFetchState
import com.nyx.nyxchat.domain.attachment.repository.IncomingAttachmentRepository
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageId
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Applies a whistle gateway's `navia-media/1.0/fetch-status` (`docs/protocols/attachments.md`, "`delivered` and `fetch-status`") to the items of
 * a message this device sent in that thread: `peer_fetch_state` per item, which is what the source
 * sees ("Received by the organisation", "The organisation doesn't accept this file", "Expired",
 * "Couldn't be opened by the organisation").
 *
 * It is applied under the rules of a receipt (`IncomingDeliveredReceiptHandler`): only a frame whose
 * sender Navia proved (unpack returns no other), whose `from` resolves through the pairwise lookup
 * to a whistle thread whose organisation participant it is, the thread DID the accept bound; and
 * only to a message of that thread that this device sent there, under its whistle DID. A pending
 * whistle's opener DID resolves to nothing, and a direct or group conversation is not a whistle
 * thread: anything else is dropped, and the dispatch stage ACKs it like every frame. Unknown ids
 * and indices are ignored, and each item takes its first report only, so a repeat changes nothing.
 * A `fetch-status` gets no receipt and no notification, and this handler stores nothing else.
 *
 * Apps never send one. An item that moves to `fetched` is marked for the deletion of its
 * blob in the same write ([IncomingAttachmentRepository.applyFetchStatus]); the transfer layer sends
 * the `blob-delete`.
 */
@Singleton
class IncomingFetchStatusHandler @Inject constructor(
    private val messageRepository: MessageRepository,
    private val incomingAttachments: IncomingAttachmentRepository,
) {

    suspend fun handleMessage(message: String) {
        try {
            val json = JSONObject(message)
            if (json.optString(FIELD_TYPE, "") != MESSAGE_TYPE) return

            val from = json.optString(FIELD_FROM, "")
            if (from.isBlank()) {
                Logger.d(TAG, "Fetch status with no sender DID ignored")
                return
            }

            // Whistle threads only, which the pairwise lookup finds once the accept has bound the thread DID
            val thread = messageRepository.findConversationByParticipantDid(from)
            if (thread == null || thread.type != ConversationType.WHISTLE) {
                Logger.d(TAG, "Fetch status outside a whistle thread dropped")
                return
            }
            val ourDid = thread.participants.firstOrNull { it.isCurrentUser }?.userId
            if (ourDid == null || ourDid == from) {
                Logger.d(TAG, "Fetch status with no usable sender relationship dropped")
                return
            }

            val body = json.opt(FIELD_BODY) as? JSONObject
            val messageId = (body?.opt(FIELD_MESSAGE) as? String)?.takeIf(MessageId::isValid)
            val entries = body?.opt(FIELD_ITEMS) as? JSONArray
            if (messageId == null || entries == null) {
                Logger.d(TAG, "Fetch status with no usable message or items dropped")
                return
            }

            // A message this device sent in this thread, named by its wire id under our DID there; any
            // other id is ignored, an inbound message that carries the same id included
            val sent = messageRepository.findMessage(ourDid, messageId)
            if (sent == null || sent.conversationId != thread.id) {
                Logger.d(TAG, "Fetch status for no message of ours in the thread ignored")
                return
            }

            val statuses = readStatuses(entries)
            if (statuses.isEmpty()) return
            val moved = incomingAttachments.applyFetchStatus(sent.id, statuses)
            // A count only: message ids and DIDs are the metadata this app protects
            Logger.d(TAG, "Fetch status moved $moved of ${statuses.size} item(s)")
        } catch (e: CancellationException) {
            // The handler runs on the WebSocket scope; swallowing a cancellation here would keep
            // the coroutine alive past the disconnect that caused it.
            throw e
        } catch (e: JSONException) {
            // The same bytes read the same way on every run, so a retry cannot help: settled, and
            // the journal ACKs it. Fixed text only.
            Logger.d(TAG, "Unreadable fetch status ignored")
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser. Rethrown: the
            // journal keeps the frame PENDING and sends no ACK, so it is handled again.
            Logger.e(TAG, "Exception while handling a fetch status: ${e.javaClass.simpleName}")
            throw e
        }
    }

    /**
     * The status of each item index the entries name, the first entry for an index winning. An
     * entry that is not an object, whose `index` is not a JSON integer of a descriptor's item
     * positions, or whose `status` is not one of the attachments protocol's four, is ignored.
     */
    private fun readStatuses(entries: JSONArray): Map<Int, PeerFetchState> {
        val statuses = LinkedHashMap<Int, PeerFetchState>()
        for (position in 0 until entries.length()) {
            val entry = entries.opt(position) as? JSONObject ?: continue
            val index = (entry.opt(FIELD_INDEX) as? Int)?.takeIf { it in 0 until MAX_ITEMS } ?: continue
            val status = STATUSES[entry.opt(FIELD_STATUS) as? String] ?: continue
            statuses.putIfAbsent(index, status)
        }
        return statuses
    }

    private companion object {
        const val TAG = "FetchStatus"
        const val MESSAGE_TYPE = "https://didcomm.org/navia-media/1.0/fetch-status"

        const val FIELD_TYPE = "type"
        const val FIELD_FROM = "from"
        const val FIELD_BODY = "body"
        const val FIELD_MESSAGE = "message"
        const val FIELD_ITEMS = "items"
        const val FIELD_INDEX = "index"
        const val FIELD_STATUS = "status"

        /** A descriptor has at most ten items, so no index past 9 names one. */
        const val MAX_ITEMS = 10

        val STATUSES = mapOf(
            "fetched" to PeerFetchState.FETCHED,
            "expired" to PeerFetchState.EXPIRED,
            "corrupt" to PeerFetchState.CORRUPT,
            "refused" to PeerFetchState.REFUSED,
        )
    }
}
