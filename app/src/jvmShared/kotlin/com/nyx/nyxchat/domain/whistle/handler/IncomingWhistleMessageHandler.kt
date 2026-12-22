package com.nyx.nyxchat.domain.whistle.handler

import com.nyx.nyxchat.domain.message.handler.IncomingDeliveredReceiptHandler
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.notification.notificationKindOf
import com.nyx.nyxchat.domain.rebind.DidRebind
import com.nyx.nyxchat.domain.whistle.model.WhistleInboundResult
import com.nyx.nyxchat.domain.whistle.repository.WhistleRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Routes the organisation-side whistle messages to [WhistleRepository]
 * (`docs/protocols/whistles.md`, "Handshake messages"): the accept, the `busy` answer, the close and the
 * `thread-rebind`.
 *
 * Mirrors `IncomingChatMessageHandler`: the WebSocket layer hands every unpacked message to every
 * registered handler, so anything that is not a whistle accept, busy, close or rebind is ignored silently —
 * that is the normal case, not an error.
 *
 * Deliberately thin. The sender proof is not checked here: Navia's unpack returns a message only
 * when its `from` is the DID of the key that authcrypted the frame. An accept's `from` must be the
 * opener DID the whistle was opened to, and a close's `from` (a thread DID, or the opener DID)
 * decides which thread ends. All validation
 * of the nonce, the organisation and the recipient lives in the repository next to the pending
 * record it has to be checked against; splitting it would leave two places that each believe the
 * other did the checking.
 *
 * The accept (`navia-whistle/2.0/accept`) comes from the opener DID and names the thread DID in
 * `body.thread_did`. After it, this asks [IncomingDeliveredReceiptHandler] to replay the
 * `delivered` receipts held for that thread DID, the one the repository binds the organisation
 * participant to (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"). An operator's browser sends the first message's
 * receipt from the thread DID once it has stored it, and a receipt can still arrive before the
 * accept is applied, while the thread DID resolves to nothing. The replay resolves the DID afresh
 * under the receipt rules, so it moves something only when `thread_did` resolves to a conversation
 * at that point, under the same checks as a live receipt.
 *
 * An accept that bound the thread and a close that ended it go to [IncomingNotifier] as a whistle
 * message (`docs/protocols/push.md`, "What a woken app does"): each changes what the source sees in the thread, and
 * may carry the organisation's text. The `thread-rebind` (`navia-whistle/2.0/thread-rebind`) moves a
 * thread to a new thread DID inside the ratchet; it changes nothing the source sees, so it notifies
 * nobody, and it is the only one of the four that never travels bare. Like the accept, it is followed
 * by a replay of the `delivered` receipts held for the DID it names, which the repository has bound by
 * then or left alone. A redelivered or refused one changes nothing and notifies
 * nobody. Neither does one for a muted whistle, the same as a muted conversation's messages in
 * `IncomingChatMessageHandler` and as its advertise without the `message` wake; the mute holds
 * back only the notification, so a muted accept still replays the held receipts.
 */
@Singleton
class IncomingWhistleMessageHandler @Inject constructor(
    private val whistleRepository: WhistleRepository,
    private val deliveredReceiptHandler: IncomingDeliveredReceiptHandler,
    private val incomingNotifier: IncomingNotifier,
    private val didRebind: DidRebind,
) {

    suspend fun handleMessage(message: String) {
        try {
            val json = JSONObject(message)
            val type = json.optString(FIELD_TYPE, "")
            if (type != DidCommTypes.WHISTLE_ACCEPT && type != DidCommTypes.WHISTLE_BUSY && type != DidCommTypes.WHISTLE_CLOSE && type != TYPE_WHISTLE_REBIND && type != DidCommTypes.DID_REBIND) return // Not a whistle message

            when (type) {
                // A contact's move to a new DID: no notification, the chat looks the same
                DidCommTypes.DID_REBIND -> didRebind.applyReceived(message)
                DidCommTypes.WHISTLE_ACCEPT -> {
                    notifyIfUnmuted(whistleRepository.handleWhistleAccept(message))
                    // After the repository, so the thread DID is bound when the replay resolves it.
                    val threadDid = json.optJSONObject(FIELD_BODY)?.optString(FIELD_THREAD_DID, "").orEmpty()
                    if (threadDid.isNotBlank()) deliveredReceiptHandler.replayDeferred(threadDid)
                }
                // The answer that the newsroom is busy: no notification, the chat shows it
                DidCommTypes.WHISTLE_BUSY -> whistleRepository.handleWhistleBusy(message)
                DidCommTypes.WHISTLE_CLOSE -> notifyIfUnmuted(whistleRepository.handleWhistleClose(message))
                // No notification: the thread looks the same to the source. Receipts that the new DID
                // sent before the participant pointed at it are held under it, so they are replayed
                TYPE_WHISTLE_REBIND -> {
                    whistleRepository.handleWhistleRebind(message)
                    val threadDid = json.optJSONObject(FIELD_BODY)?.optString(FIELD_THREAD_DID, "").orEmpty()
                    if (threadDid.isNotBlank()) deliveredReceiptHandler.replayDeferred(threadDid)
                }
            }
        } catch (e: CancellationException) {
            // The handler runs on the WebSocket scope; swallowing a cancellation here would keep
            // the coroutine alive past a disconnect and break structured concurrency.
            throw e
        } catch (e: JSONException) {
            // The same bytes read the same way on every run, so a retry cannot help: settled, and
            // the journal ACKs it. Fixed text only.
            Logger.d(TAG, "Unreadable whistle message ignored")
        } catch (e: Exception) {
            // No identifiers: the message type is the most this may say about something that
            // failed to parse. Rethrown: the journal keeps the frame PENDING and sends no ACK, so
            // it is handled again.
            Logger.e(TAG, "Exception while handling an incoming whistle message: ${e.javaClass.simpleName}")
            throw e
        }
    }

    private fun notifyIfUnmuted(result: WhistleInboundResult) {
        if (result is WhistleInboundResult.Applied && !result.isMuted) {
            incomingNotifier.notifyIncoming(notificationKindOf(ConversationType.WHISTLE, result.isHidden))
        }
    }

    private companion object {
        const val TAG = "WhistleHandler"
        const val FIELD_TYPE = "type"
        const val FIELD_BODY = "body"
        const val FIELD_THREAD_DID = "thread_did"
        const val TYPE_WHISTLE_REBIND = "https://didcomm.org/navia-whistle/2.0/thread-rebind"
    }
}
