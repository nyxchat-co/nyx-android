package com.nyx.nyxchat.domain.control.handler

import com.nyx.nyxchat.domain.control.ControlFrameSender
import com.nyx.nyxchat.domain.control.InboundSync
import com.nyx.nyxchat.domain.control.ReactionCodec
import com.nyx.nyxchat.domain.control.ReactionFrame
import com.nyx.nyxchat.domain.control.resolveFor
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.notification.IncomingNotificationsClearer
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.domain.repository.ControlOutcome
import com.nyx.nyxchat.domain.repository.MessageControlRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Applies a `reaction` frame (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"): the proven sender is the
 * reactor, and one row per (message, reactor) holds their emoji, replaced when the frame's counter
 * is greater. An absent or empty emoji removes the reaction and keeps the row, so an older add that
 * arrives later cannot bring it back.
 *
 * The target is the message stored under the frame's `from` and `id`, and it has to be in the
 * conversation the sender resolves to; a target that is not stored yet is parked and applied when
 * it arrives, and a tombstoned or deleted one is left alone ([MessageControlRepository.applyReaction]).
 * A reaction changes no hint, receipt, unread count or conversation timestamp. It raises the
 * generic [NotificationKind.REACTION] notification only when someone else set it on a message of
 * ours in a chat that is neither muted nor hidden; when someone else's reaction to one of ours is
 * removed and no other such reaction is left since that notification first showed, it takes the
 * notification back.
 */
@Singleton
class IncomingReactionHandler @Inject constructor(
    private val sender: ControlFrameSender,
    private val repository: MessageControlRepository,
    private val notifier: IncomingNotifier,
    private val clearer: IncomingNotificationsClearer,
) {

    suspend fun handleMessage(message: String) {
        try {
            val json = JSONObject(message)
            if (json.optString(FIELD_TYPE, "") != ReactionCodec.TYPE_REACTION) return

            val from = json.optString(FIELD_FROM, "")
            if (from.isBlank()) return
            val body = json.opt(FIELD_BODY) as? JSONObject
            val frame = ReactionCodec.parse(body)
            if (body == null || frame == null) {
                Logger.d(TAG, "Unreadable reaction dropped")
                return
            }
            val resolved = sender.resolveFor(from, InboundSync.conversationOf(json))
            if (resolved == null) {
                Logger.d(TAG, "Reaction from a sender no conversation takes it from ignored")
                return
            }
            val outcome: ControlOutcome = repository.applyReaction(resolved.conversation.id, from, frame, body.toString())
            Logger.d(TAG, "Reaction ${outcome.name.lowercase()}")
            if (outcome == ControlOutcome.APPLIED && frame.targetSender == resolved.ourDid && from != resolved.ourDid && !InboundSync.isLate(json)) announce(resolved.conversation, frame)
        } catch (e: CancellationException) {
            throw e
        } catch (e: JSONException) {
            Logger.d(TAG, "Unreadable reaction ignored")
        } catch (e: Exception) {
            // The type only. Rethrown: the journal keeps the frame PENDING and sends no ACK, so it is handled again.
            Logger.e(TAG, "Exception while handling a reaction: ${e.javaClass.simpleName}")
            throw e
        }
    }

    private suspend fun announce(conversation: Conversation, frame: ReactionFrame) {
        if (frame.emoji != null) {
            if (!conversation.isMuted && !conversation.isHidden) notifier.notifyIncoming(NotificationKind.REACTION)
            return
        }
        val since = clearer.showingSince(NotificationKind.REACTION) ?: return
        if (!repository.hasReactionsToOurMessagesSince(since)) clearer.clearIncoming(setOf(NotificationKind.REACTION))
    }

    private companion object {
        const val TAG = "REACTION_FLOW"
        const val FIELD_TYPE = "type"
        const val FIELD_FROM = "from"
        const val FIELD_BODY = "body"
    }
}
