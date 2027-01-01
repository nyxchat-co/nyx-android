package com.nyx.nyxchat.domain.control.handler

import com.nyx.nyxchat.domain.control.ControlFrameSender
import com.nyx.nyxchat.domain.control.InboundSync
import com.nyx.nyxchat.domain.control.resolveFor
import com.nyx.nyxchat.domain.gcall.GroupCallAnnouncer
import com.nyx.nyxchat.domain.gcall.GroupCallCodec
import com.nyx.nyxchat.domain.gcall.GroupCallController
import com.nyx.nyxchat.domain.gcall.GroupCallEndCheck
import com.nyx.nyxchat.domain.gcall.GroupCallRepository
import com.nyx.nyxchat.domain.gcall.GroupCallRules
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.InboundReceivedAt
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Applies a `gcall-start`, a `gcall-end`, a `gcall-ring-key` or a `gcall-ring-key-device` (`docs/protocols/group-calls.md`, "Group frames"). The sender must
 * resolve to the group the frame names as a member that has not left; anything else is dropped, as for a `group-leave`.
 * A start makes one `group_calls` row, and announces the call once: a call id seen before is ignored,
 * so a frame the journal runs again announces nothing twice. An end closes the row and blanks its secret, unless this device is in
 * that call with others, who prove it is on: the last one of us to leave says the end. Out of the call, the starter's end counts at
 * once and any other member's once [GroupCallEndCheck] found nobody in the room. A ring key is kept for the DID that sent it, a linked
 * device's for its own, and only over an older one. The plain type is a main device's alone: one a linked device sent is dropped, as
 * is a key numbered more than [GroupCallRules.RING_KEY_MAX_AHEAD_MS] ahead of the clock.
 */
@Singleton
class IncomingGroupCallHandler @Inject constructor(
    private val sender: ControlFrameSender,
    private val calls: GroupCallRepository,
    private val announcer: GroupCallAnnouncer,
    private val controller: dagger.Lazy<GroupCallController>,
    private val endCheck: GroupCallEndCheck,
    private val notifier: IncomingNotifier,
    private val clock: StorageClock,
) {

    /** Returns whether [message] started a call that was not known here. */
    suspend fun handleMessage(message: String): Boolean {
        try {
            val json = JSONObject(message)
            when (json.optString("type", "")) {
                DidCommTypes.GCALL_START -> return start(json)
                DidCommTypes.GCALL_END -> end(json)
                // Only a main device sends the plain type: from a linked one it would replace the key of the member's own phone
                DidCommTypes.GCALL_RING_KEY -> if (json.optString(FIELD_VIA, "").isBlank()) ringKey(json, did = json.optString("from", ""))
                // Filed under the device that sent it: one that names none is nobody's device, and its key nobody's
                DidCommTypes.GCALL_RING_KEY_DEVICE -> ringKey(json, did = json.optString(FIELD_VIA, ""))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: JSONException) {
            // The same bytes read the same way on every run, so a retry cannot help: settled
            Logger.d(TAG, "Unreadable group call frame ignored")
        } catch (e: Exception) {
            // The type only. Rethrown: the journal keeps the frame PENDING and sends no ACK, so it is handled again.
            Logger.e(TAG, "Exception while handling a group call frame: ${e.javaClass.simpleName}")
            throw e
        }
        return false
    }

    private suspend fun start(json: JSONObject): Boolean {
        val from = json.optString("from", "").ifBlank { return false }
        val frame = GroupCallCodec.parseStart(json.opt("body") as? JSONObject)
        if (frame == null) {
            Logger.d(TAG, "Unreadable gcall-start dropped")
            return false
        }
        val own = InboundSync.conversationOf(json)
        val conversation = sender.resolveFor(from, own)?.conversation
        if (conversation == null || conversation.type != ConversationType.GROUP || conversation.id != frame.groupId) {
            Logger.d(TAG, "Gcall-start from a sender that is not a member of the group it names dropped")
            return false
        }
        val receivedAt = InboundReceivedAt.timestampOf(json, clock.nowMillis())
        val call = calls.record(frame, from, receivedAt, receivedAt, ownStart = own != null)
        if (call == null) {
            Logger.d(TAG, "Gcall-start of a call already known ignored")
            return false
        }
        if (own == null) announcer.started(call)?.let { notifier.notifyIncoming(it) }
        return true
    }

    private suspend fun end(json: JSONObject) {
        val from = json.optString("from", "").ifBlank { return }
        val frame = GroupCallCodec.parseEnd(json.opt("body") as? JSONObject) ?: return
        val conversation = sender.resolve(from)?.conversation
        if (conversation == null || conversation.type != ConversationType.GROUP || conversation.id != frame.groupId) {
            Logger.d(TAG, "Gcall-end from a sender that is not a member of the group it names dropped")
            return
        }
        val call = calls.get(frame.callId)
        if (call == null || call.groupId != frame.groupId) return
        val ours = controller.get().state.value
        val inIt = ours.isEngaged && ours.callId == frame.callId
        if (inIt && ours.participants.isNotEmpty()) {
            Logger.d(TAG, "Gcall-end of a call others are in with us ignored")
            return
        }
        val at = InboundReceivedAt.timestampOf(json, clock.nowMillis())
        if (inIt || from == call.starterDid) close(frame.callId, at) else endCheck.start(call) { close(frame.callId, at) }
    }

    private suspend fun close(callId: String, atMs: Long) {
        calls.end(callId, atMs)
        announcer.callEnded(callId)
        controller.get().onEndSeen(callId)
    }

    private suspend fun ringKey(json: JSONObject, did: String) {
        val from = json.optString("from", "").ifBlank { return }
        if (did.isBlank()) return
        val key = GroupCallCodec.parseRingKey(json.opt("body") as? JSONObject)
        if (key == null) {
            Logger.d(TAG, "Unreadable gcall-ring-key dropped")
            return
        }
        val conversation = sender.resolve(from)?.conversation
        if (conversation == null || conversation.type != ConversationType.GROUP || conversation.id != key.groupId) {
            Logger.d(TAG, "Gcall-ring-key from a sender that is not a member of the group it names dropped")
            return
        }
        // Far above our clock it would stand over every key made after it
        val latest = clock.nowMillis() + GroupCallRules.RING_KEY_MAX_AHEAD_MS
        if (key.n > latest) {
            Logger.d(TAG, "Gcall-ring-key numbered ahead of the clock dropped")
            return
        }
        calls.storeRingKey(key.groupId, did, key, latest)
    }

    private companion object {
        const val TAG = "GCALL_FLOW"

        /** The linked device a frame came from; its `from` is that device's root. */
        const val FIELD_VIA = "via"
    }
}
