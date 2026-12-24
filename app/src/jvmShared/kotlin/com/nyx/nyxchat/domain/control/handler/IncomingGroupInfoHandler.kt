package com.nyx.nyxchat.domain.control.handler

import com.nyx.nyxchat.domain.control.ControlFrameSender
import com.nyx.nyxchat.domain.control.InboundSync
import com.nyx.nyxchat.domain.control.ProfileCodec
import com.nyx.nyxchat.domain.control.resolveFor
import com.nyx.nyxchat.domain.group.PendingGroupFrameBuffer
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
 * Applies a `group-info` frame: the name and the picture the group's creator gave it. The sender must resolve to
 * the group the frame names and be the creator this device recorded for it
 * ([MessageControlRepository.applyGroupName]); a frame from any other member is dropped. One that arrives
 * while the creator is not recorded yet, or from a sender the roster does not name yet, is kept in
 * [PendingGroupFrameBuffer] and handled again once a roster has been applied. One our own other device sent
 * (`sync`) is ours only in a group this account created, and is never kept.
 */
@Singleton
class IncomingGroupInfoHandler @Inject constructor(
    private val sender: ControlFrameSender,
    private val repository: MessageControlRepository,
    private val pendingFrames: PendingGroupFrameBuffer,
) {

    suspend fun handleMessage(message: String) {
        try {
            val json = JSONObject(message)
            if (json.optString("type", "") != DidCommTypes.GROUP_INFO) return

            val from = json.optString("from", "")
            if (from.isBlank()) return
            val frame = ProfileCodec.parseGroupInfo(json.opt("body") as? JSONObject)
            if (frame == null) {
                Logger.d(TAG, "Unreadable group-info dropped")
                return
            }
            val own = InboundSync.conversationOf(json)
            val conversation = sender.resolveFor(from, own)?.conversation
            val wireId = json.optString("id", "")
            if (conversation == null && own == null && wireId.isNotBlank()) {
                // A member whose roster has not arrived yet
                pendingFrames.hold(json, from, wireId)
                return
            }
            if (conversation == null || conversation.type != ConversationType.GROUP || conversation.id != frame.groupId) {
                Logger.d(TAG, "Group-info from a sender that is not a member of the group it names ignored")
                return
            }
            if (own == null && wireId.isNotBlank() && !repository.hasGroupCreator(conversation.id)) {
                pendingFrames.hold(json, from, wireId)
                return
            }
            val receivedAt = InboundReceivedAt.timestampOf(json, System.currentTimeMillis())
            val renamed = frame.name?.let { repository.applyGroupName(conversation.id, from, it, receivedAt) } == true
            val pictured = frame.avatar?.let { repository.applyGroupAvatar(conversation.id, from, it, receivedAt) } == true
            val applied = renamed || pictured
            Logger.d(TAG, "Group-info ${if (applied) "adopted" else "changed nothing"}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: JSONException) {
            // The same bytes read the same way on every run, so a retry cannot help: settled
            Logger.d(TAG, "Unreadable group-info ignored")
        } catch (e: Exception) {
            // The type only. Rethrown: the journal keeps the frame PENDING and sends no ACK, so it is handled again.
            Logger.e(TAG, "Exception while handling a group-info: ${e.javaClass.simpleName}")
            throw e
        }
    }

    private companion object {
        const val TAG = "PROFILE_FLOW"
    }
}
