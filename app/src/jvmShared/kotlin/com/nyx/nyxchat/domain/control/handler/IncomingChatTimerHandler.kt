package com.nyx.nyxchat.domain.control.handler

import com.nyx.nyxchat.domain.control.ChatTimerCodec
import com.nyx.nyxchat.domain.control.ControlFrameSender
import com.nyx.nyxchat.domain.control.InboundSync
import com.nyx.nyxchat.domain.control.resolveFor
import com.nyx.nyxchat.domain.model.InboundReceivedAt
import com.nyx.nyxchat.domain.repository.MessageControlRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Applies a `chat-timer` frame (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"): a member of a
 * direct or group chat sets the chat's disappearing-messages setting, so the change shows without a
 * message.
 *
 * The sender is proven before the frame gets here, and [ControlFrameSender] makes it a party of one
 * direct or group conversation (a whistle refuses the frame whole: its timer is device-local and
 * nothing on the wire changes it). The setting is adopted when it supersedes the stored one, with
 * its system line, in one transaction ([MessageControlRepository.applyChatTimer]); a replay finds
 * the stored one equal and changes nothing. The handler does database work only: no notification,
 * hint, receipt, unread or conversation-timestamp change. The system line is drawn at the time the
 * mediator delivered the frame, when the pipeline wrote one into it, so a change that waited for the
 * device lands where it happened in the chat and not at the bottom.
 */
@Singleton
class IncomingChatTimerHandler @Inject constructor(
    private val sender: ControlFrameSender,
    private val repository: MessageControlRepository,
) {

    suspend fun handleMessage(message: String) {
        try {
            val json = JSONObject(message)
            if (json.optString(FIELD_TYPE, "") != ChatTimerCodec.TYPE_CHAT_TIMER) return

            val from = json.optString(FIELD_FROM, "")
            if (from.isBlank()) return
            val timer = ChatTimerCodec.ofFrame(json.opt(FIELD_BODY) as? JSONObject)
            if (timer == null) {
                Logger.d(TAG, "Unreadable chat-timer dropped")
                return
            }
            val resolved = sender.resolveFor(from, InboundSync.conversationOf(json))
            if (resolved == null) {
                Logger.d(TAG, "Chat-timer from a sender no conversation takes it from ignored")
                return
            }
            val changed = repository.applyChatTimer(resolved.conversation.id, from, timer, receivedAt = InboundReceivedAt.timestampOf(json, System.currentTimeMillis()))
            Logger.d(TAG, "Chat-timer ${if (changed) "adopted" else "changed nothing"}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: JSONException) {
            // The same bytes read the same way on every run, so a retry cannot help: settled
            Logger.d(TAG, "Unreadable chat-timer ignored")
        } catch (e: Exception) {
            // The type only. Rethrown: the journal keeps the frame PENDING and sends no ACK, so it is handled again.
            Logger.e(TAG, "Exception while handling a chat-timer: ${e.javaClass.simpleName}")
            throw e
        }
    }

    private companion object {
        const val TAG = "CHAT_TIMER_FLOW"
        const val FIELD_TYPE = "type"
        const val FIELD_FROM = "from"
        const val FIELD_BODY = "body"
    }
}
