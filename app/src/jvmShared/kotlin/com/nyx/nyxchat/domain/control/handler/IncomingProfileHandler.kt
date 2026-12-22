package com.nyx.nyxchat.domain.control.handler

import com.nyx.nyxchat.domain.control.ControlFrameSender
import com.nyx.nyxchat.domain.control.ProfileCodec
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.InboundReceivedAt
import com.nyx.nyxchat.domain.repository.MessageControlRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Applies a `profile` frame: the name a contact, or a member of one of our groups, goes by now.
 *
 * [ControlFrameSender] makes the sender a party of one direct or group conversation; a whistle
 * thread, the note and a DID no conversation knows drop the frame. In a direct chat the new name
 * replaces the contact's own, with a system line, and the picture replaces or removes theirs; in a
 * group it replaces the member's name, with no line, and a picture is ignored.
 * Database work only: no notification, receipt, unread or conversation-timestamp change.
 */
@Singleton
class IncomingProfileHandler @Inject constructor(
    private val sender: ControlFrameSender,
    private val repository: MessageControlRepository,
) {

    suspend fun handleMessage(message: String) {
        try {
            val json = JSONObject(message)
            if (json.optString("type", "") != DidCommTypes.PROFILE) return

            val from = json.optString("from", "")
            if (from.isBlank()) return
            val frame = ProfileCodec.parseProfile(json.opt("body") as? JSONObject)
            if (frame == null) {
                Logger.d(TAG, "Unreadable profile dropped")
                return
            }
            val conversation = sender.resolve(from)?.conversation
            if (conversation == null) {
                Logger.d(TAG, "Profile from a sender no conversation takes it from ignored")
                return
            }
            val direct = conversation.type == ConversationType.DIRECT
            val name = frame.name
            var applied = false
            if (name != null) {
                applied = if (direct) {
                    repository.applyPeerName(conversation.id, from, name, InboundReceivedAt.timestampOf(json, System.currentTimeMillis()))
                } else {
                    repository.applyMemberName(conversation.id, from, name)
                }
            }
            // A picture is shared with contacts only: one from a group DID is not read
            val avatar = frame.avatar
            if (avatar != null && direct && repository.applyPeerAvatar(conversation.id, avatar)) applied = true
            Logger.d(TAG, "Profile ${if (applied) "adopted" else "changed nothing"}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: JSONException) {
            // The same bytes read the same way on every run, so a retry cannot help: settled
            Logger.d(TAG, "Unreadable profile ignored")
        } catch (e: Exception) {
            // The type only. Rethrown: the journal keeps the frame PENDING and sends no ACK, so it is handled again.
            Logger.e(TAG, "Exception while handling a profile: ${e.javaClass.simpleName}")
            throw e
        }
    }

    private companion object {
        const val TAG = "PROFILE_FLOW"
    }
}
