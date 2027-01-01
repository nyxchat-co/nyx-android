package com.nyx.nyxchat.domain.group.handler

import com.nyx.nyxchat.domain.control.ChatTimerCodec
import com.nyx.nyxchat.domain.control.InboundSync
import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.group.PendingGroupFrameBuffer
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.GroupInviteAcceptOutcome
import com.nyx.nyxchat.domain.model.GroupLeaveOutcome
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.model.GroupRemoveOutcome
import com.nyx.nyxchat.domain.model.InboundChannel
import com.nyx.nyxchat.domain.model.InboundReceivedAt
import com.nyx.nyxchat.domain.model.IncomingGroupInvite
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MessageDeletionRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.sync.HeardAction
import com.nyx.nyxchat.utils.DisplayNameSanitizer
import com.nyx.nyxchat.utils.PeerDid
import com.nyx.nyxchat.utils.logging.Logger
import com.nyx.nyxchat.utils.logging.redact
import kotlinx.coroutines.CancellationException
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Handles incoming group-related DIDComm messages from WebSocket.
 *
 * Processes:
 * - group-invite: Store as incoming invite for user to accept/reject; one to a group we are
 *   already in is answered at once from our group DID there (`docs/protocols/groups.md`, "Creating and joining")
 * - group-invite-accept: Validate nonce, add member, deliver the queued member list; an accept
 *   from a member the group already lists only settles the invite
 * - group-members: Update local member list for the group
 * - group-leave: Mark the sender as a member who left the group
 * - group-refused: Close a group whose inviter did not take us in
 * - group-remove: Mark the member it names as removed, or close the group when it names us; only
 *   from the group's creator (`docs/protocols/groups.md`, "Leaving and removal")
 *
 * Everything this class reads comes off the wire, so it parses and validates only. Deciding what
 * the local database should look like is [GroupRepository]'s job — including which of two
 * competing display names to trust.
 *
 * `from` is the sender Navia proved: the unpack returns a message only when `from` is the DID of the
 * key that authcrypted the frame, so a frame whose sender is not proven never gets here. The roster decides who may
 * post in the group. An invite's `from` is the pairwise DID the repository looks the inviter up by
 * and names the invite after. An accept's `from` becomes the new member's group DID, or the group
 * DID the contact we invited is linked to, and the nonce it has to match only proves the frame's
 * author saw our invite, not that `from` is theirs. The optional `invitee` in both bodies is the
 * pairwise DID the invite was addressed to, and the accepter's echo of it; the repository decides
 * what it binds. A leave's `from` is the member it removes from the group. A removal's `from` has to
 * be the group's creator, as our own member record names it; the repository checks that.
 *
 * Every type is idempotent under the inbound journal's replay, which runs a frame again when its
 * first run died part way, and after a restore, when the journal is empty and an old frame is
 * delivered again: the repository decides each from the state in the database (an invite already
 * stored, an accept whose invite is no longer pending, a roster that changes nothing, a member who
 * already left, a removal of one already gone), so a second run changes nothing. A failure the
 * repository reports as a [GroupFailure] is its refusal, which no retry changes, and is logged;
 * any other (a database error) is rethrown, so the journal keeps the frame for a retry.
 */
@Singleton
class IncomingGroupMessageHandler @Inject constructor(
    private val groupRepository: GroupRepository,
    private val pendingFrames: PendingGroupFrameBuffer,
    private val messageDeletion: MessageDeletionRepository,
    private val messages: MessageRepository,
) {
    companion object {
        private const val TAG = "GROUP_MESSAGE_FLOW"
    }

    /**
     * Check if this message is a group message type we handle.
     */
    fun isGroupMessage(messageType: String): Boolean = messageType == DidCommTypes.GROUP_INVITE ||
        messageType == DidCommTypes.GROUP_INVITE_ACCEPT ||
        messageType == DidCommTypes.GROUP_MEMBERS ||
        messageType == DidCommTypes.GROUP_LEAVE ||
        messageType == DidCommTypes.GROUP_REFUSED ||
        messageType == DidCommTypes.GROUP_REMOVE

    /**
     * Handle incoming group message from WebSocket.
     * @return true if message was handled, false if not a group message
     */
    suspend fun handleMessage(message: String): Boolean = try {
        val messageJson = JSONObject(message)
        val messageType = messageJson.optString("type", "")

        val own = InboundSync.conversationOf(messageJson)
        if (own != null) {
            handleOwn(messageType, own, messageJson)
            isGroupMessage(messageType)
        } else {
            when (messageType) {
                DidCommTypes.GROUP_INVITE -> {
                    handleGroupInvite(messageJson)
                    true
                }
                DidCommTypes.GROUP_INVITE_ACCEPT -> {
                    handleGroupInviteAccept(messageJson)
                    true
                }
                DidCommTypes.GROUP_MEMBERS -> {
                    handleGroupMembers(messageJson)
                    true
                }
                DidCommTypes.GROUP_LEAVE -> {
                    handleGroupLeave(messageJson)
                    true
                }
                DidCommTypes.GROUP_REFUSED -> {
                    handleGroupRefused(messageJson)
                    true
                }
                DidCommTypes.GROUP_REMOVE -> {
                    handleGroupRemove(messageJson)
                    true
                }
                else -> false // Not a group message
            }
        }
    } catch (e: CancellationException) {
        // Cancellation travels up untouched, as in every other inbound handler: the ordered
        // inbound pipeline that awaits this call decides whether its stage is stopping.
        throw e
    } catch (e: JSONException) {
        // The same bytes read the same way on every run, so a retry cannot help: settled, and the
        // journal ACKs it. Fixed text only.
        Logger.d(TAG, "Unreadable group message ignored")
        false
    } catch (e: Exception) {
        // Rethrown: the journal keeps the frame PENDING and sends no ACK, so it is handled again.
        Logger.e(TAG, "Exception handling group message: ${e.javaClass.simpleName}")
        throw e
    }

    /**
     * A group frame our own other device sent (`sync`, protocol 7.7). A leave makes this device
     * leave the group too, which tells the members from its own group DID. A removal is made here as
     * well, which the repository does only in a group this account created: this device may know
     * members the other one does not, and tells them too. A roster is the main device's, which alone
     * learns who took its invites (any other is dropped before it gets here), and adds the members it names. An
     * invite or an accept changes nothing here.
     */
    private suspend fun handleOwn(messageType: String, conversationId: String, messageJson: JSONObject) {
        val body = messageJson.optJSONObject("body")
        if (body == null || body.optString("group_id", "") != conversationId) return
        val heard = HeardAction(messageJson.optString("id"), InboundReceivedAt.of(messageJson) ?: System.currentTimeMillis())
        when (messageType) {
            DidCommTypes.GROUP_LEAVE ->
                groupRepository.leaveGroup(conversationId, eraseMine = body.opt("erase") == true, heard)
                    .onFailure { retryUnlessRefused(it) }
            DidCommTypes.GROUP_REMOVE -> {
                val removed = body.optString("did", "")
                if (removed.isBlank()) return
                groupRepository.removeMember(conversationId, removed, heard).onFailure { retryUnlessRefused(it) }
            }
            DidCommTypes.GROUP_MEMBERS -> handleGroupMembers(messageJson)
            else -> Logger.d(TAG, "Group frame of our other device needs no change here")
        }
    }

    /**
     * Handle incoming group-invite message.
     * Store as pending incoming invite for user to accept/reject.
     */
    private suspend fun handleGroupInvite(messageJson: JSONObject) {
        Logger.i(TAG, "📨 Received group-invite message")

        val from = messageJson.optString("from", "")
        val body = messageJson.optJSONObject("body") ?: return

        val groupId = body.optString("group_id", "")
        val inviterGroupDid = body.optString("did", "")
        val nonce = body.optString("nonce", "")
        val groupName = DisplayNameSanitizer.cut(body.optString("group_name", ""), DisplayNameSanitizer.MAX_CODE_POINTS)
        val inviterName = DisplayNameSanitizer.cut(body.optString("inviter_name", ""), DisplayNameSanitizer.MAX_CODE_POINTS)
        // Optional: an inviter on an older client names nobody
        val invitee = body.optString("invitee", "").takeIf { it.isNotBlank() }
        // Optional: an inviter on an older client, or one who does not know who created the
        // group, names no creator; the roster of the inviter can name it later
        val adminDid = body.optString("admin_did", "").takeIf { it.isNotBlank() }

        // The inviter's keys for the Olm session our accept starts
        val bundle = PeerBundle.decode(body.optJSONObject("rk"))

        if (groupId.isBlank() || inviterGroupDid.isBlank() || nonce.isBlank() || bundle == null) {
            Logger.e(TAG, "Invalid group-invite: missing required fields")
            return
        }

        // `from` is the inviter's pairwise DID — the channel we already have a chat on. The name
        // in the body is only a fallback: the repository prefers the name we know them by from
        // that DIRECT conversation, which is not attacker-controlled.
        val invite = IncomingGroupInvite(
            groupId = groupId,
            groupName = groupName,
            inviterGroupDid = inviterGroupDid,
            inviterPairwiseDid = from,
            inviterName = inviterName,
            nonce = nonce,
            receivedAt = System.currentTimeMillis(),
            inviteePairwiseDid = invitee,
            adminDid = adminDid,
            bundle = bundle,
            // Optional, and read as a message's is, with a bound on the revision it seeds: a timer that cannot be read is no timer, never a refusal
            timer = ChatTimerCodec.ofInvite(body.opt(ChatTimerCodec.FIELD_TIMER)),
        )

        val result = groupRepository.storeIncomingInvite(invite)
        if (result.isSuccess) {
            // Storing the invite is the notification: it lands in the pending-invites Room Flow
            // behind GetPendingGroupInvitesUseCase, which is what drives the invite modal. Success
            // also covers an invite the repository dropped (a duplicate, a stranger, a group DID
            // already in use) or stored as accepted and answered (one to a group we are already
            // in), so this line claims no outcome; the repository logs which.
            Logger.i(TAG, "✅ Group invite processed")
        } else {
            Logger.e(TAG, "❌ Failed to store group invite: ${result.exceptionOrNull()?.javaClass?.simpleName}")
            retryUnlessRefused(result.exceptionOrNull())
        }
    }

    /**
     * Handle incoming group-invite-accept message.
     *
     * Validates the nonce and adds the new member. The repository queues the updated roster for
     * every other member in the same transaction, and [GroupRepository.broadcastMemberList] then
     * delivers that queue. Whatever cannot go out now stays queued for the reconnect sweep, so the
     * accept is finished either way. Only counts reach the log.
     *
     * An accept from a group DID the group already lists comes from a device that joined through
     * someone else and answered our invite from the DID it has (`docs/protocols/groups.md`, "Creating and joining"). The
     * repository settles the invite and nothing more, and no roster goes out: the group has not
     * changed.
     */
    private suspend fun handleGroupInviteAccept(messageJson: JSONObject) {
        Logger.i(TAG, "📨 Received group-invite-accept message")

        val from = messageJson.optString("from", "") // Accepter's group DID
        val body = messageJson.optJSONObject("body") ?: return

        val groupId = body.optString("group_id", "")
        val nonce = body.optString("nonce", "")
        val accepterName = DisplayNameSanitizer.cut(body.optString("name", ""), DisplayNameSanitizer.MAX_CODE_POINTS)
        // Optional: the accepter's pairwise DID with us, which an older client leaves out
        val invitee = body.optString("invitee", "").takeIf { it.isNotBlank() }

        if (groupId.isBlank() || nonce.isBlank() || from.isBlank()) {
            Logger.e(TAG, "Invalid group-invite-accept: missing required fields")
            return
        }

        // Validate that we sent an invite with this nonce. An early filter only: markInviteAccepted
        // checks the invite and the accepter's DID again inside the transaction that records the
        // accept, so what it writes never rests on this read alone.
        val originalInvite = groupRepository.validateInviteAccept(nonce, groupId)
        if (originalInvite == null) {
            Logger.e(TAG, "❌ Invalid accept: no matching pending invite found")
            return
        }

        Logger.d(TAG, "✅ Valid accept from ${redact(from)}")

        // Mark invite as accepted and add member
        val result = groupRepository.markInviteAccepted(
            nonce = nonce,
            accepterGroupDid = from,
            accepterName = accepterName.ifBlank { originalInvite.contactName },
            accepterPairwiseDid = invitee,
            receivedAt = InboundReceivedAt.timestampOf(messageJson, System.currentTimeMillis()),
        )

        val outcome = result.getOrElse { error ->
            Logger.e(TAG, "❌ Failed to process accept: ${error.javaClass.simpleName}")
            retryUnlessRefused(error)
            return
        }
        if (outcome == GroupInviteAcceptOutcome.ALREADY_MEMBER) {
            Logger.i(TAG, "✅ Invite settled by a member the group already lists; no roster to send")
            // The accept now ties that member to an invite that was out before what the group held
            messages.flushGroupQueue(groupId)
            pendingFrames.release(groupId)
            return
        }

        Logger.i(TAG, "✅ Member added, broadcasting updated member list")
        groupRepository.broadcastMemberList(groupId)
            .onSuccess { fanOut ->
                if (fanOut.isComplete) {
                    Logger.i(TAG, "Roster sent to ${fanOut.sent} member(s)")
                } else {
                    Logger.w(
                        TAG,
                        "Roster sent to ${fanOut.sent} member(s); ${fanOut.queued} queued for the next connection",
                    )
                }
            }
            .onFailure { error ->
                // The type only: a throwable handed to Logger reaches logcat unsanitised in debug builds.
                Logger.e(TAG, "Roster broadcast failed: ${error.javaClass.simpleName}")
            }
        // What we wrote while no invitee had joined goes out now, before anything that can throw:
        // a run of this accept again finds it answered and would not get here
        messages.flushGroupQueue(groupId)
        // Messages the accepter sent before this accept, which no roster of ours would hand back
        pendingFrames.release(groupId)
    }

    /**
     * Handle incoming group-members message.
     *
     * The body carries `group_id` because the sender's DID alone is not enough to route the
     * update: a member list can arrive from a peer whose group DID we have not recorded yet
     * (they joined through someone else), and that is exactly the case the list is meant to fix.
     *
     * Routing is not authorisation, though. "Who may send the roster" (`docs/protocols/groups.md`) has three
     * conditions: we hold our own member record for the group and the sender is a known member of
     * it other than us, which the repository checks, and the sender is proven, which is checked
     * here. `from` is chosen by whoever built the frame, and the roster decides who may post in the
     * group, so a roster whose sender Navia did not authenticate stops before the repository.
     */
    private suspend fun handleGroupMembers(messageJson: JSONObject) {
        Logger.i(TAG, "📨 Received group-members message")

        val from = messageJson.optString("from", "") // Sender's group DID
        val body = messageJson.optJSONObject("body") ?: return
        val groupId = body.optString("group_id", "")
        val membersArray = body.optJSONArray("members") ?: return
        val own = InboundSync.conversationOf(messageJson) != null

        if (groupId.isBlank() || from.isBlank()) {
            Logger.e(TAG, "Invalid group-members: missing group_id or sender")
            return
        }

        if (membersArray.length() == 0) {
            Logger.d(TAG, "Empty members list, skipping")
            return
        }

        // Parse members
        val members = mutableListOf<GroupMember>()
        for (i in 0 until membersArray.length()) {
            val memberJson = membersArray.optJSONObject(i) ?: continue
            val name = DisplayNameSanitizer.cut(memberJson.optString("name", ""), DisplayNameSanitizer.MAX_CODE_POINTS)
            val did = memberJson.optString("did", "")
            // The group's creator (`docs/protocols/groups.md`, "Leaving and removal"); only a literal true counts
            val isAdmin = memberJson.opt("admin") == true

            // A nameless member is still a member — the UI falls back to the DID tail. A member
            // with no DID is unroutable and gets dropped.
            if (did.isNotBlank()) {
                members.add(GroupMember(name = name, groupDid = did, isAdmin = isAdmin))
            }
        }

        if (members.isEmpty()) {
            Logger.d(TAG, "No valid members parsed")
            return
        }

        Logger.i(TAG, "📋 Received ${members.size} member(s) in update")

        // The repository decides whether this sender is allowed to rewrite the roster; the
        // sender's DID has to travel with the list for it to make that call.
        val result = groupRepository.updateGroupMembers(groupId, from, members, InboundReceivedAt.timestampOf(messageJson, System.currentTimeMillis()), own)
        if (result.isSuccess) {
            Logger.i(TAG, "✅ Group members updated")
            // Messages of members this roster just added, which arrived ahead of it
            pendingFrames.release(groupId)
        } else {
            Logger.e(TAG, "❌ Failed to update group members: ${result.exceptionOrNull()?.javaClass?.simpleName}")
            retryUnlessRefused(result.exceptionOrNull())
        }
    }

    /**
     * Handle incoming group-leave message (`docs/protocols/groups.md`, "Leaving and removal").
     *
     * Accepted under three conditions: the sender is authenticated, which is checked here; we
     * hold our own member record for `group_id`, and `from` is a current member of that group and
     * not one of our own group DIDs, which [GroupRepository.recordMemberLeft] checks in the
     * transaction that writes. No other authorisation is needed, because a member removes only
     * themselves. With `"erase": true` the member's own messages in the group are erased first
     * ([MessageDeletionRepository.applyDeleteAllFrom]), and nobody else's. Without the first condition any member could remove any other, for good.
     *
     * Every drop logs fixed text only: no DID, group id or name.
     */
    private suspend fun handleGroupLeave(messageJson: JSONObject) {
        Logger.i(TAG, "📨 Received group-leave message")

        val from = messageJson.optString("from", "") // The leaving member's group DID
        val body = messageJson.optJSONObject("body")
        val groupId = body?.optString("group_id", "").orEmpty()

        if (groupId.isBlank() || from.isBlank()) {
            Logger.e(TAG, "Invalid group-leave: missing group_id or sender")
            return
        }

        // The messages go first, so a crash between the two steps is repaired by the redelivered
        // frame. Only a current member of this very group has any to erase.
        if (body?.opt("erase") == true && groupRepository.findGroupIdByMemberDid(from) == groupId) {
            messageDeletion.applyDeleteAllFrom(groupId, from)
        }

        // Only the leaver's own phone names the next admin: a copy from a linked device of theirs carries `via` and names nobody
        val successor = (body?.opt("admin") as? String)?.takeIf { it.isNotBlank() && it.length <= PeerDid.MAX_CHARS && !messageJson.has("via") && InboundChannel.isRatchet(messageJson) }

        groupRepository.recordMemberLeft(groupId, from, InboundReceivedAt.timestampOf(messageJson, System.currentTimeMillis()), successor, fromLinkedDevice = messageJson.has("via"))
            .onSuccess { outcome ->
                when (outcome) {
                    GroupLeaveOutcome.LEFT -> Logger.i(TAG, "✅ Member left the group")
                    GroupLeaveOutcome.ALREADY_LEFT -> Logger.d(TAG, "group-leave from a member who already left; nothing changed")
                    GroupLeaveOutcome.NOT_OUR_GROUP -> Logger.w(TAG, "group-leave for a group we are not a member of ignored")
                    GroupLeaveOutcome.UNKNOWN_MEMBER -> Logger.w(TAG, "group-leave from a sender who is not a member of the group ignored")
                    GroupLeaveOutcome.OUR_OWN_DID -> Logger.w(TAG, "group-leave from one of our own group DIDs ignored")
                }
            }
            .onFailure { error ->
                // The type only: a throwable handed to Logger reaches logcat unsanitised in debug builds.
                Logger.e(TAG, "❌ Failed to record group-leave: ${error.javaClass.simpleName}")
                retryUnlessRefused(error)
            }
    }

    /**
     * Handle incoming group-refused message (`docs/protocols/groups.md`, "A refused accept"): the
     * member who invited us did not take us in. Who may close what is checked in the transaction
     * that writes ([GroupRepository.recordInviteRefused]); every other one changes nothing.
     */
    private suspend fun handleGroupRefused(messageJson: JSONObject) {
        val from = messageJson.optString("from", "")
        val groupId = messageJson.optJSONObject("body")?.optString("group_id", "").orEmpty()

        if (groupId.isBlank() || from.isBlank()) {
            Logger.e(TAG, "Invalid group-refused: missing group_id or sender")
            return
        }

        groupRepository.recordInviteRefused(groupId, from)
            .onSuccess { closed -> Logger.i(TAG, if (closed) "✅ We were not taken in; the group is closed" else "group-refused changed nothing") }
            .onFailure { error ->
                Logger.e(TAG, "❌ Failed to record group-refused: ${error.javaClass.simpleName}")
                retryUnlessRefused(error)
            }
    }

    /**
     * Handle incoming group-remove message (`docs/protocols/groups.md`, "Leaving and removal").
     *
     * Accepted under these conditions: the sender is authenticated, which is checked here; we hold
     * our own member record for `group_id`, `from` is the group's creator as that record names it
     * and has not left, and `did` is not the creator, which [GroupRepository.recordMemberRemoved]
     * checks in the transaction that writes. Only the creator may remove a member, so without the
     * first two any member could remove any other, for good. A removal that names us closes the
     * group here, and a `group-leave` goes only to the members who joined through us. While we do
     * not know who created the group, the repository keeps the removal and decides once a roster
     * names the creator.
     *
     * Every drop logs fixed text only: no DID, group id or name.
     */
    private suspend fun handleGroupRemove(messageJson: JSONObject) {
        Logger.i(TAG, "📨 Received group-remove message")

        val from = messageJson.optString("from", "") // The creator's group DID
        val body = messageJson.optJSONObject("body")
        val groupId = body?.optString("group_id", "").orEmpty()
        val removedDid = body?.optString("did", "").orEmpty() // The removed member's group DID

        if (groupId.isBlank() || from.isBlank() || removedDid.isBlank()) {
            Logger.e(TAG, "Invalid group-remove: missing group_id, member or sender")
            return
        }

        groupRepository.recordMemberRemoved(
            groupId,
            from,
            removedDid,
            InboundReceivedAt.timestampOf(messageJson, System.currentTimeMillis()),
            left = body?.optBoolean("left") == true,
            deliveredAt = InboundReceivedAt.of(messageJson),
        )
            .onSuccess { outcome ->
                when (outcome) {
                    GroupRemoveOutcome.REMOVED -> Logger.i(TAG, "✅ Member removed from the group")
                    GroupRemoveOutcome.REMOVED_UNKNOWN -> Logger.i(TAG, "✅ A member we did not know yet recorded as removed")
                    GroupRemoveOutcome.REMOVED_US -> Logger.i(TAG, "✅ The group's creator removed us; the group is closed")
                    GroupRemoveOutcome.PENDING_CREATOR -> Logger.i(TAG, "group-remove kept until its sender is known to be the group's admin")
                    GroupRemoveOutcome.ALREADY_GONE -> Logger.d(TAG, "group-remove for a member who already left; nothing changed")
                    GroupRemoveOutcome.NOT_OUR_GROUP -> Logger.w(TAG, "group-remove for a group we are not a member of ignored")
                    GroupRemoveOutcome.NOT_CREATOR -> Logger.w(TAG, "group-remove from a sender who is not the group's creator ignored")
                    GroupRemoveOutcome.NAMES_CREATOR -> Logger.w(TAG, "group-remove naming the group's creator ignored")
                    GroupRemoveOutcome.DID_IN_USE -> Logger.w(TAG, "group-remove naming a DID held elsewhere on this device ignored")
                    GroupRemoveOutcome.OUR_OWN_DID -> Logger.w(TAG, "group-remove from one of our own group DIDs ignored")
                }
            }
            .onFailure { error ->
                // The type only: a throwable handed to Logger reaches logcat unsanitised in debug builds.
                Logger.e(TAG, "❌ Failed to record group-remove: ${error.javaClass.simpleName}")
                retryUnlessRefused(error)
            }
    }

    /**
     * Rethrows [error] unless it is the repository's own refusal ([GroupFailure]) or absent: a
     * refusal is the same on every run, while any other failure (a database error) may clear, so
     * the inbound journal must keep the frame.
     */
    private fun retryUnlessRefused(error: Throwable?) {
        if (error != null && error !is GroupFailure) throw error
    }
}
