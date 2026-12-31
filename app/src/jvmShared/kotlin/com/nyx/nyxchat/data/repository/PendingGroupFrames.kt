package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.GroupPendingFrameDao
import com.nyx.nyxchat.data.local.database.entity.GroupPendingFrameEntity
import com.nyx.nyxchat.data.sync.SyncStore
import com.nyx.nyxchat.domain.attachment.handler.IncomingAttachmentMessageHandler
import com.nyx.nyxchat.domain.chat.handler.IncomingChatMessageHandler
import com.nyx.nyxchat.domain.control.InboundSync
import com.nyx.nyxchat.domain.control.handler.IncomingGroupInfoHandler
import com.nyx.nyxchat.domain.group.PendingGroupFrameBuffer
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.sync.StaleListHandler
import com.nyx.nyxchat.utils.isStoreFailure
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * Holds the chat, attachment and group-info frames of a group member the roster does not name yet,
 * and the group-info frames that arrived before the roster recorded the group's creator.
 *
 * A member's first message can arrive before the roster that adds them, and the handlers could not
 * file it, so it was dropped and ACKed. [hold] keeps it in Room instead, so it survives a restart,
 * and [release] hands it to the handlers again, oldest first, once a roster has added the sender.
 * The group is the one our own group DID in the frame's `to` belongs to, since the frame names no
 * group.
 *
 * The buffer is bounded: [AppConstants.Group.MAX_PENDING_FRAMES_PER_GROUP] frames per group, of
 * which one sender holds [AppConstants.Group.MAX_PENDING_FRAMES_PER_SENDER], for
 * [AppConstants.Group.PENDING_FRAME_MAX_AGE_MS], and [AppConstants.Group.MAX_PENDING_BYTES_PER_GROUP]
 * bytes, no frame over its type's size cap. What exceeds a bound is dropped silently, from the
 * sender who holds the most first, and the rows go with the conversation and when we leave or are
 * removed. A sender who never becomes a
 * member leaves nothing but rows that age out, and no handler retries them.
 */
@Singleton
class PendingGroupFrames internal constructor(
    private val frameDao: GroupPendingFrameDao,
    private val memberDao: GroupMemberDao,
    private val messageRepository: MessageRepository,
    private val chatHandler: Provider<IncomingChatMessageHandler>,
    private val attachmentHandler: Provider<IncomingAttachmentMessageHandler>,
    private val groupInfoHandler: Provider<IncomingGroupInfoHandler>,
    private val staleList: Provider<StaleListHandler>,
    private val sync: Provider<SyncStore>,
    private val clock: () -> Long,
) : PendingGroupFrameBuffer {
    @Inject
    constructor(
        frameDao: GroupPendingFrameDao,
        memberDao: GroupMemberDao,
        messageRepository: MessageRepository,
        chatHandler: Provider<IncomingChatMessageHandler>,
        attachmentHandler: Provider<IncomingAttachmentMessageHandler>,
        groupInfoHandler: Provider<IncomingGroupInfoHandler>,
        staleList: Provider<StaleListHandler>,
        sync: Provider<SyncStore>,
    ) : this(frameDao, memberDao, messageRepository, chatHandler, attachmentHandler, groupInfoHandler, staleList, sync, System::currentTimeMillis)

    override suspend fun hold(frame: JSONObject, from: String, wireId: String): Boolean {
        val groupId = groupAddressedBy(frame)
        if (groupId == null || messageRepository.getConversationById(groupId) == null) {
            Logger.d(TAG, "Frame from a DID no conversation knows dropped")
            return false
        }
        // A frame the release is handing back asked to be kept again: its row stays
        releasing[rowKey(groupId, from, wireId)]?.set(true)
        val text = frame.toString()
        if (text.toByteArray(Charsets.UTF_8).size > maxBytesOf(frame)) {
            Logger.d(TAG, "Frame over its size cap dropped")
            return false
        }
        val now = clock()
        frameDao.deleteOlderThan(now - AppConstants.Group.PENDING_FRAME_MAX_AGE_MS)
        val inserted = frameDao.insert(
            GroupPendingFrameEntity(groupId = groupId, senderDid = from, wireId = wireId, frame = text, receivedAt = now),
        ) != DUPLICATE_ROW
        frameDao.trimSender(groupId, from, AppConstants.Group.MAX_PENDING_FRAMES_PER_SENDER)
        trimGroup(groupId)
        if (inserted) Logger.d(TAG, "Frame from a sender the roster does not name yet kept")
        return inserted
    }

    /**
     * Deletes each frame once its handler returns and it has been looked at for a relay. A frame whose handler or relay throws stays, as does one
     * the handler held again, for the next roster; the others are still handed back, and a failure
     * is thrown at the end so the roster that triggered this is not ACKed and runs again, which
     * applying a roster allows.
     */
    override suspend fun release(groupId: String) {
        pruneExpired()
        val failures = ArrayList<Exception>()
        for (row in frameDao.getReleasable(groupId)) {
            val heldAgain = AtomicBoolean(false)
            releasing[rowKey(row.groupId, row.senderDid, row.wireId)] = heldAgain
            try {
                when (JSONObject(row.frame).optString("type", "")) {
                    DidCommTypes.CHAT_MESSAGE -> chatHandler.get().handleMessage(row.frame)
                    DidCommTypes.ATTACHMENT -> attachmentHandler.get().handleMessage(row.frame)
                    DidCommTypes.GROUP_INFO -> groupInfoHandler.get().handleMessage(row.frame)
                }
                if (heldAgain.get()) {
                    Logger.d(TAG, "Frame held again on release stays")
                } else {
                    // Only now does the frame have a chat, which a linked device may have to be told of too
                    staleList.get().handleMessage(row.frame, newCall = false, tookAway = false)
                    frameDao.delete(row.id)
                    // A linked device's: relayed late, so filed with no notification of its own
                    if (InboundSync.isLate(JSONObject(row.frame))) sync.get().tellOfLate(setOf(row.groupId))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures += e
                Logger.e(TAG, "Kept frame failed on release: ${e.javaClass.simpleName}")
            } finally {
                releasing.remove(rowKey(row.groupId, row.senderDid, row.wireId))
            }
        }
        failures.firstOrNull { it.isStoreFailure() }?.let { throw it }
        check(failures.isEmpty()) { "${failures.size} held frame(s) failed on release" }
    }

    override suspend fun pruneExpired() {
        frameDao.deleteOlderThan(clock() - AppConstants.Group.PENDING_FRAME_MAX_AGE_MS)
    }

    /** While [groupId] is over a bound, the sender holding the most loses its oldest frame. */
    private suspend fun trimGroup(groupId: String) {
        while (frameDao.count(groupId) > AppConstants.Group.MAX_PENDING_FRAMES_PER_GROUP ||
            frameDao.totalBytes(groupId) > AppConstants.Group.MAX_PENDING_BYTES_PER_GROUP
        ) {
            val sender = frameDao.heaviestSender(groupId) ?: return
            frameDao.deleteOldestOf(groupId, sender)
        }
    }

    private fun maxBytesOf(frame: JSONObject): Int = when (frame.optString("type", "")) {
        DidCommTypes.ATTACHMENT -> AppConstants.Group.MAX_PENDING_ATTACHMENT_FRAME_BYTES
        else -> AppConstants.Group.MAX_PENDING_CHAT_FRAME_BYTES
    }

    private fun rowKey(groupId: String, sender: String, wireId: String) = "$groupId|$sender|$wireId"

    private suspend fun groupAddressedBy(frame: JSONObject): String? {
        val to = frame.optJSONArray("to") ?: return null
        for (i in 0 until to.length()) {
            val did = to.optString(i, "")
            if (did.isNotBlank()) memberDao.findGroupIdByOurDid(did)?.let { return it }
        }
        return null
    }

    /** The frames a [release] is handing to a handler now, each flagged when that handler holds it again. */
    private val releasing = ConcurrentHashMap<String, AtomicBoolean>()

    private companion object {
        const val TAG = "PENDING_GROUP_FRAMES"
        const val DUPLICATE_ROW = -1L
    }
}
