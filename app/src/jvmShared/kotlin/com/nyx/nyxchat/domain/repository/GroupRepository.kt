package com.nyx.nyxchat.domain.repository

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.GroupAdmin
import com.nyx.nyxchat.domain.model.GroupFanOutResult
import com.nyx.nyxchat.domain.model.GroupInvite
import com.nyx.nyxchat.domain.model.GroupInviteAcceptOutcome
import com.nyx.nyxchat.domain.model.GroupInviteStanding
import com.nyx.nyxchat.domain.model.GroupLeaveOutcome
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.model.GroupRemoveOutcome
import com.nyx.nyxchat.domain.model.IncomingGroupInvite
import com.nyx.nyxchat.domain.sync.HeardAction
import com.nyx.nyxchat.domain.sync.SentSync
import kotlinx.coroutines.flow.Flow

/**
 * Repository interface for group chat operations.
 *
 * Handles group creation, invite management, member tracking,
 * and group message routing. All group communication flows through
 * existing pairwise channels for privacy.
 */
interface GroupRepository {

    // Group Creation & Management

    /**
     * Creates a new group and generates our group DID for it.
     *
     * The group DID is registered with the mediator before the call returns; a registration
     * failure fails the whole creation rather than leaving an unroutable group behind. A creation
     * that fails after the DID was minted (a failed registration or write, a throw or a
     * cancellation) withdraws the DID with its closing advertise, since nothing on this device
     * receives on it.
     *
     * @param groupName Display name for the group
     * @return The created group conversation. Its `id` is the protocol `group_id` — the two are
     *   the same value everywhere in the group flow, so a conversation id can be passed straight
     *   to [sendGroupInvite], [getOurGroupDid] and [getOtherMemberDids].
     */
    suspend fun createGroup(groupName: String): Result<Conversation>

    /**
     * Gets our group DID for a specific group.
     */
    suspend fun getOurGroupDid(groupId: String): String?

    /**
     * Gets the current members of a group; members who left are not listed.
     */
    fun getGroupMembers(groupId: String): Flow<List<GroupMember>>

    /**
     * Every member a group has listed, those who left included, for naming the senders of its
     * messages: a member who left keeps the name their old messages are signed with.
     */
    fun getGroupSenders(groupId: String): Flow<List<GroupMember>>

    /**
     * The names of the members who left, by group ID and then by their group DID, across every
     * group. A member who left is no longer a conversation participant, so the chat-list preview
     * and message search read their name from here to sign the member's old messages.
     */
    fun getLeftMemberNames(): Flow<Map<String, Map<String, String>>>

    /**
     * What the user calls the members of our groups who are contacts, by group DID, for naming senders outside the chat screen.
     * Shown on this phone only; a contact whose chat is hidden is not here.
     */
    suspend fun getMemberNicknames(): Map<String, String>

    /** Who administers [groupId], as our rows record it, followed as they change ([GroupAdmin]). */
    fun observeGroupAdmin(groupId: String): Flow<GroupAdmin>

    /**
     * The groups whose creator removed us, and that we have not joined and left again since
     * (`docs/protocols/groups.md`, "Leaving and removal"). A group conversation that is CLOSED and listed here was closed by
     * a removal, not by our own leave.
     */
    fun getGroupsWeWereRemovedFrom(): Flow<Set<String>>

    /**
     * Gets member DIDs for message routing (excludes self and members who left).
     */
    suspend fun getOtherMemberDids(groupId: String): List<String>

    /**
     * The group a peer's group DID belongs to, for routing an inbound frame from that DID.
     *
     * Fails closed. Our own group DID always resolves to null, so a frame that claims to come from
     * us is never filed as inbound or allowed to confirm our messages. A DID that more than one
     * group lists also resolves to null: the frame carries nothing else that says which group it
     * belongs to.
     *
     * A member who left resolves to null, like a stranger, so their frames are dropped.
     *
     * @return the group id (which is also the group conversation's id), or null when no other
     *   current member uses [groupDid], when one of our own membership rows carries it, or when
     *   members of more than one group carry it.
     */
    suspend fun findGroupIdByMemberDid(groupDid: String): String?

    // Outgoing Invites (we send)

    /**
     * Creates and sends a group invite to a contact.
     * Uses the existing pairwise channel with the contact.
     *
     * Refused, with nothing stored or sent, when the group's creator removed the contact
     * ([GroupInviteStanding.removedPairwiseDids]) and we are not the creator: anybody else's invite
     * would undo the creator's removal. This device can tell only for a contact it ties to a group
     * DID the removal ended, which a member who joined through somebody else often cannot. The
     * rest is refused on the invitee's device ([storeIncomingInvite], [acceptIncomingInvite]), and
     * an accept is checked again once it arrives ([markInviteAccepted]). Every other contact, a
     * member who left included, can be invited, and accepts under a new group DID.
     *
     * @param groupId The group to invite to
     * @param contactPairwiseDid The contact's pairwise DID (from existing 1:1 chat)
     * @param contactName The name we know them by
     * @return The created invite with nonce for validation
     */
    suspend fun sendGroupInvite(
        groupId: String,
        contactPairwiseDid: String,
        contactName: String,
    ): Result<GroupInvite>

    /**
     * Where the contacts this device ties to [groupId] stand for an invite to it, for the
     * add-members picker (`docs/protocols/groups.md`).
     *
     * A contact is tied to a group DID by the accept of an invite of ours that linked them
     * ([markInviteAccepted]), and by an invite of theirs to us that we accepted, the one we joined
     * through or one stored as accepted ([storeIncomingInvite]). Then, first match wins:
     * - a tied group DID is a current member of the group: a member;
     * - an invite of ours to them is still PENDING: invited;
     * - a tied group DID's membership was ended by the creator's removal, and we are not the
     *   creator: removed, which only the creator may invite back.
     *
     * Everybody else can be invited: a member who left, somebody whose invite was rejected or
     * cancelled, a contact whose accept linked no group DID, and a member we cannot tie to a
     * contact. Blank DIDs are left out.
     */
    suspend fun getInviteStanding(groupId: String): GroupInviteStanding

    /**
     * Stores an invite as waiting for its turn for each of [invites], a contact's pairwise DID and the name we know them
     * by, in one transaction and before any of them is sent: an app that closes part way through a round sends the rest later.
     */
    suspend fun queueGroupInvites(groupId: String, invites: List<Pair<String, String>>) = Unit

    /** Sends the queued invites a pass may take: with no [link] those nothing holds, with a mailbox's [link] its own. */
    suspend fun sendQueuedInvites(link: String? = null) = Unit

    /**
     * Whether an invite we sent for [groupId] by [writtenAt] still waits for its answer: a message
     * written then, in a group with no member to take it yet, may still get one.
     */
    suspend fun hasPendingInvites(groupId: String, writtenAt: Long): Boolean

    /**
     * The members of [groupId] a message written at [writtenAt] never goes to: each joined after it,
     * and not through an invite of ours that was out by then (`docs/protocols/groups.md`, "Messages").
     */
    suspend fun getMembersJoinedAfter(groupId: String, writtenAt: Long): List<String>

    /**
     * Validates an incoming group-invite-accept message.
     * Checks that nonce and groupId match an invite that is pending, or that our own leave
     * cancelled ([markInviteAccepted] then owes its accepter our `group-leave`).
     *
     * An early filter: [markInviteAccepted] checks the invite again inside the transaction that
     * records the accept.
     *
     * @return The original invite if valid, null otherwise
     */
    suspend fun validateInviteAccept(nonce: String, groupId: String): GroupInvite?

    /**
     * Marks an outgoing invite as accepted, adds the member, and queues the roster for every
     * other member, all in one transaction.
     *
     * Queuing here rather than in [broadcastMemberList] ties the roster obligation to the member
     * row: the accept frame is already recorded as processed and the invite is no longer
     * PENDING, so a roster lost between two separate commits would never be redelivered.
     *
     * The invite is read and checked inside the same transaction, so nothing can claim
     * [accepterGroupDid] or settle the invite between the checks and the writes. Refused with a
     * failure, and nothing written, when the invite is gone or no longer PENDING, or when
     * [accepterGroupDid] is new to the invite's group and already in use on this device outside
     * it: another group has a row for it (our own included), another conversation names it as a
     * participant, or it is the mediator's DID. The invite then stays as it was and no roster is
     * queued.
     *
     * An accept from a DID the group already lists ([GroupInviteAcceptOutcome.ALREADY_MEMBER]) is
     * the answer of a device that joined through someone else (`docs/protocols/groups.md`, "Creating and joining"). It marks
     * the invite accepted and nothing more: the member's row stays as it is, whatever name the
     * accept carries, the conversation is not touched, and no roster is queued, because the group
     * has not changed.
     *
     * The invite also records [accepterGroupDid] as the group DID the contact we invited answered
     * from, but only when the accept names that contact: [accepterPairwiseDid], the accept's
     * `invitee`, has to be the pairwise DID the invite went to. The nonce alone only proves that
     * the accept's author saw the invite, and a contact can relay an invite of ours to someone
     * else. The link is also skipped when it would contradict a link this device already holds
     * for the group: the DID answered for another contact, the contact answered from another DID,
     * or an invite to us tied either of them to someone else. An accept that names nobody (an
     * older client), names someone else, or contradicts a link is accepted all the same, and
     * links nobody.
     *
     * When we did not create the group, an accept from a DID new to it is refused, and the invite
     * marked REJECTED, while this device ties the contact the invite went to to a group DID the
     * creator's removal ended, and to no current member: the removal may have arrived after the
     * invite went out, and only the creator may invite back a member it removed.
     *
     * An accept of an invite our own leave cancelled ([leaveGroup]) writes no member and fails
     * too, but first queues our `group-leave` for [accepterGroupDid] from the group DID the invite
     * came from, and delivers it as the leave does.
     *
     * @param accepterPairwiseDid The pairwise DID the accept says its author has in their chat
     *   with us (the body's `invitee`), or null when it names none
     * @param receivedAt when the mediator received the frame; it only sets the time of the
     *   "joined" line in the chat
     * @return whether a new member joined, which is when the caller delivers the queued roster
     */
    suspend fun markInviteAccepted(
        nonce: String,
        accepterGroupDid: String,
        accepterName: String,
        accepterPairwiseDid: String? = null,
        receivedAt: Long = System.currentTimeMillis(),
    ): Result<GroupInviteAcceptOutcome>

    // Incoming Invites (we receive)

    /**
     * Stores an incoming group invite we received, or drops it without storing anything.
     *
     * Dropped: an invite we already hold (same nonce and group), an invite from a pairwise DID we
     * have no DIRECT chat with, and an invite whose group DID is the inviter's own pairwise DID or
     * is already in use on this device outside the invite's group (another group's row, ours
     * included, another conversation's participant, or the mediator's DID).
     *
     * An invite to a group we already have our own member row in is stored as ACCEPTED: it never
     * reaches [getPendingIncomingInvites], and it ties its inviter to their group DID for
     * [getInviteStanding]. When the invite's group DID is a current member of that group other
     * than us, and the invite is addressed to us (its [IncomingGroupInvite.inviteePairwiseDid] is
     * our DID in the DIRECT chat it came over), the inviter is owed an answer (`docs/protocols/groups.md`, "Creating and joining"):
     * `group-invite-accept` from the group DID we already hold there, with the invite's nonce, our
     * name in the group and that pairwise DID, the frame a normal accept sends. No group DID is
     * minted and the group is not written again. An inviter whose group DID the group does not
     * list gets no answer, so our group DID never goes to a DID outside the group. Neither does an
     * invite addressed to someone else, or to nobody: a contact could relay us an invite a member
     * sent to them, and our answer would settle it.
     *
     * An invite to a group whose creator removed us, which we have not joined again since, is
     * stored as REJECTED unless it is the creator's own (it names its inviter's group DID as
     * [IncomingGroupInvite.adminDid]): only the creator may invite back a member it removed, and
     * an inviter can tell only the contacts it can tie to the removal.
     *
     * Every other invite is stored as PENDING.
     *
     * The answer is queued in the transaction that stores the invite, in the invite answer
     * outbox, and goes to the socket right after the commit. Whatever does not go out waits for the
     * reconnect sweep ([resendPendingInviteAnswer]); the queue keeps one answer per invite, and
     * lets go of it once the group is no longer ACTIVE for us.
     *
     * @return success both when the invite is stored and when it is dropped, so a caller cannot
     *   tell the two apart, and whether or not an answer went out; failure only when a read or
     *   write throws.
     */
    suspend fun storeIncomingInvite(invite: IncomingGroupInvite): Result<Unit>

    /** The incoming invite [inviteId], or null when there is none. */
    suspend fun getIncomingInvite(inviteId: String): IncomingGroupInvite?

    /** The id of our invite into [groupId] from the member [inviterGroupDid], one that still waits first, then the newest. Null when we have none. */
    suspend fun findIncomingInviteId(groupId: String, inviterGroupDid: String): String?

    /**
     * Groups whose answer to an invite is still owed to its inviter, oldest queue first.
     */
    suspend fun getGroupsWithPendingInviteAnswer(): List<String>

    /**
     * Replays the invite answer outbox of [groupId]: the `group-invite-accept` each queued invite
     * is owed, from our group DID there, with the name our member row holds now. With [from], only what is
     * owed from that group DID of ours, as in every replay below. A row goes once
     * its frame has been ACKed by the mediator, and unsent once the answer is no longer owed: the
     * group is not ACTIVE for us, we are in it under another group DID, or the inviter is no longer
     * a current member.
     *
     * @return success with the counts of this attempt; failure only when the queue could not be
     *   read or written.
     */
    suspend fun resendPendingInviteAnswer(groupId: String, from: String? = null): Result<GroupFanOutResult>

    /**
     * Gets all pending incoming invites.
     */
    fun getPendingIncomingInvites(): Flow<List<IncomingGroupInvite>>

    /**
     * Accepts an incoming group invite.
     *
     * Creates our group DID, registers it with the mediator, sends the accept message to the
     * inviter and creates the group conversation locally. A mediator registration failure aborts
     * the accept before anything is sent. The accept names our pairwise DID in the DIRECT chat the
     * invite came over, so the inviter links us to our group DID only when that is the DID they
     * invited ([markInviteAccepted]).
     *
     * Refused with a failure when the inviter's group DID cannot be written into the group: it is
     * the inviter's own pairwise DID, or it is already in use on this device outside the group (the
     * same rule [storeIncomingInvite] applies). The check runs twice: before a group DID is minted,
     * which covers invites stored before the intake checked, and again inside the transaction that
     * writes the group, because a roster applied while the accept was going out can claim the DID.
     * Either refusal marks the invite REJECTED and writes nothing else, so the invite modal does
     * not offer it again. The second one comes after the accept went out, so the inviter lists us
     * in a group this device never joins.
     *
     * Refused the same way, before a group DID is minted, when the group's creator removed us and
     * the invite is not the creator's own, the rule [storeIncomingInvite] applies; this covers an
     * invite that was already PENDING when the removal arrived.
     *
     * An accept that ends after our group DID was minted without writing the group (a failed
     * registration or send, the refusal inside the transaction, a throw or a cancellation)
     * withdraws the DID with its closing advertise, as a leave does.
     *
     * @param inviteId The invite to accept
     * @param ourDisplayName Our name to share with the group. May be blank — peers then render
     *   the DID tail rather than a placeholder name.
     * @return The group conversation id (equal to the protocol `group_id`)
     */
    suspend fun acceptIncomingInvite(
        inviteId: String,
        ourDisplayName: String,
    ): Result<String>

    /**
     * Rejects an incoming group invite.
     */
    suspend fun rejectIncomingInvite(inviteId: String): Result<Unit>

    // Member Updates

    /**
     * Updates group members from a group-members message.
     *
     * Adds every member the group does not list yet and rewrites the group conversation's
     * participants to match. An existing row is never replaced: our own membership row stays
     * untouched, and a member we already know keeps the name we hold, except the sender, who may
     * rename themselves with a non-blank name. A new entry whose group DID is already in use on
     * this device outside [groupId] (another group's row, ours included, another conversation's
     * participant, or the mediator's DID) is skipped, and the rest still applies. Only the first
     * `AppConstants.Group.MAX_ROSTER_ENTRIES` entries of [members] are applied.
     *
     * A member who left is never added back: the roster entry for their DID finds their tombstone
     * and is skipped.
     *
     * The roster also names the group's creator (`docs/protocols/groups.md`, "Leaving and removal"). When it is recorded on
     * our row now, our roster is queued for the members who joined through our invites and goes
     * out after the commit, and the removals kept while the creator was unknown
     * ([recordMemberRemoved]) are settled in the same transaction: the creator's are applied, after
     * the roster's new members, and every other one is discarded. One that removes us closes the
     * group as a removal from the creator does. When we created the group, every member the
     * roster adds is queued for each removal we made in it, and those go out after the commit too;
     * whatever does not go out now waits for the reconnect sweep.
     *
     * Two authorisation checks gate the write, and both must hold:
     * - we have our own membership row for [groupId], so the group is one we actually joined;
     * - [senderGroupDid] is already a known non-self member of that group who has not left.
     *
     * Both are read in the transaction that writes the roster, so a leave or a removal that
     * commits while the roster waits for its turn stays in force.
     *
     * Without the second check any peer who learns a group id could rewrite that group's roster,
     * inserting DIDs that then become valid message senders.
     *
     * @param senderGroupDid the `from` DID of the group-members frame
     * @param receivedAt when the mediator received the frame; it only sets the time of the
     *   "joined" lines in the chat
     * @param own the list came from our main device, by `sync`: [senderGroupDid] is ours, so the second check does not apply
     */
    suspend fun updateGroupMembers(
        groupId: String,
        senderGroupDid: String,
        members: List<GroupMember>,
        receivedAt: Long = System.currentTimeMillis(),
        own: Boolean = false,
    ): Result<Unit>

    /**
     * Records a `group-leave`: [memberGroupDid] left [groupId] (`docs/protocols/groups.md`, "Leaving and removal").
     *
     * The caller has already checked that Navia authenticated the sender. This checks the other
     * two conditions inside the transaction that writes: we hold our own member record for
     * [groupId], and [memberGroupDid] is a current member of it and not one of our own group DIDs.
     * When both hold, one transaction marks the member's row as a tombstone (`left_at`, reason
     * `LEFT`), rewrites the group conversation's participants from the remaining members and drops
     * the member's rows from the roster outbox. A second leave for the same member changes
     * nothing.
     *
     * A leave that a linked device of the admin sent ([fromLinkedDevice]) keeps the session with the admin, whose own phone
     * may still say who takes over: it goes when that frame has been taken, or after 30 days ([purgeEndedKeys]).
     *
     * [successorDid] is the member the leave names as the next admin, given only for a leave whose sender's own phone sent it.
     * It is kept on the leaver's tombstone, their own DID where their phone named nobody, and the first word stays. The group is
     * handed to the member named when the leaver is its admin
     * (`docs/protocols/groups.md`, "Handing the group over").
     *
     * @return success with what happened ([GroupLeaveOutcome.LEFT] is the only outcome that removed
     *   anybody); failure only when a read or write throws.
     */
    suspend fun recordMemberLeft(
        groupId: String,
        memberGroupDid: String,
        receivedAt: Long = System.currentTimeMillis(),
        successorDid: String? = null,
        fromLinkedDevice: Boolean = false,
    ): Result<GroupLeaveOutcome>

    /** Looks again at who the admin of [groupId] is: a member's DID moved, and a leave may have named the new one. */
    suspend fun settleAdmin(groupId: String): Result<Unit>

    /** [settleAdmin] for every group that may need it: one whose turn was lost to a lock or a kill. */
    suspend fun settleAdmins()

    /**
     * Records a `group-refused`: [inviterGroupDid] says that it did not take us into [groupId] (`docs/protocols/groups.md`,
     * "A refused accept"). The caller has already checked that Navia authenticated the sender. The group closes here, as after
     * a removal, when that sender invited us, the invite named somebody else as the creator, this device holds no row for the
     * creator and knows no other current member. Anything else changes nothing.
     *
     * @return success with whether the group was closed; failure only when a read or write throws.
     */
    suspend fun recordInviteRefused(groupId: String, inviterGroupDid: String): Result<Boolean>

    /**
     * Records a `group-remove` (`docs/protocols/groups.md`, "Leaving and removal"): [senderGroupDid] removed
     * [removedGroupDid] from [groupId].
     *
     * The caller has already checked that Navia authenticated the sender. This checks the rest in
     * the transaction that writes: we hold our own member record for [groupId], [senderGroupDid]
     * is the group's creator as that record names it, not one of our own DIDs and not a member
     * who left, and [removedGroupDid] is not the creator. Anything else is dropped without a
     * write. A creator the group holds no row for yet is taken: we joined through somebody else,
     * and the roster that names the creator has not arrived.
     *
     * While our record names no creator yet, a removal that passes every check that does not need
     * the creator is kept instead ([GroupRemoveOutcome.PENDING_CREATOR]): at most
     * `AppConstants.Group.MAX_PENDING_REMOVALS_PER_MEMBER` per sender who is a current member,
     * and `AppConstants.Group.MAX_PENDING_REMOVALS_FROM_NON_MEMBERS` in all from every other
     * sender, the oldest of the same bound going first, so no flood of other senders pushes out a
     * member's. It is applied once a roster records its sender as the creator, and discarded once
     * one records somebody else ([updateGroupMembers]).
     *
     * - [removedGroupDid] is another current member: the same writes as [recordMemberLeft], with
     *   reason `REMOVED`.
     * - [removedGroupDid] is a DID the group has no row for: it gets a tombstone with reason
     *   `REMOVED`, so a roster that still lists it does not add it, unless this device holds the
     *   DID elsewhere.
     * - [removedGroupDid] is our own group DID there: the group closes on this device as our own
     *   leave closes it ([leaveGroup]), with its history kept and sending off. The leave is owed to
     *   every current member when [deliveredAt], the mediator's time of the removal, is our clock's
     *   time or close to it, and otherwise only to the members who joined through our invites. The
     *   membership is recorded as ended by a removal, and the closing advertise of the DID and that
     *   leave follow the commit.
     *
     * With [left] the creator tells us of a member who left while we were away: the same checks and
     * writes, with reason `LEFT`. On a device that was not away it is a removal like any other.
     *
     * @return success with what happened; failure only when a read or write throws.
     */
    suspend fun recordMemberRemoved(
        groupId: String,
        senderGroupDid: String,
        removedGroupDid: String,
        receivedAt: Long = System.currentTimeMillis(),
        left: Boolean = false,
        deliveredAt: Long? = null,
    ): Result<GroupRemoveOutcome>

    /**
     * Removes [memberGroupDid] from [groupId] as the group's creator, and tells every member
     * (`docs/protocols/groups.md`, "Leaving and removal").
     *
     * One transaction, run only for an ACTIVE group we created, and for a current member other
     * than us:
     * - a `group_remove_outbox` row for every current member other than us, the removed member
     *   included, carrying the group DID we send from; a member a roster adds later is queued
     *   for it then ([updateGroupMembers]);
     * - the member's row becomes a tombstone with reason `REMOVED`, the conversation's
     *   participants follow, and the member's rows leave the roster outbox.
     *
     * Once that has committed, the `group-remove` frames go to the socket, even when the caller is
     * cancelled meanwhile; whatever does not go out now waits for the reconnect sweep
     * ([resendPendingRemove]).
     *
     * @return success with the counts of this first delivery once the removal has committed;
     *   failure when we did not create [groupId], the group is not ACTIVE, [memberGroupDid] is not
     *   a current member other than us, or the transaction failed, in which case nothing changed.
     *
     * The transaction also owes the removal to our other devices ([SentSync]). [heard] is the removal of
     * one of them, which this device carries out as its own.
     */
    suspend fun removeMember(groupId: String, memberGroupDid: String, heard: HeardAction? = null): Result<GroupFanOutResult>

    /**
     * Groups whose `group-remove` is still owed to at least one member, oldest queue first.
     */
    suspend fun getGroupsWithPendingRemove(): List<String>

    /**
     * Replays the remove outbox of [groupId]: a fresh `group-remove` for each removed member to
     * every member still queued for it. A row goes once its frame has been ACKed by the mediator.
     *
     * @return success with the counts of this attempt; failure only when the queue could not be
     *   read or written.
     */
    suspend fun resendPendingRemove(groupId: String, from: String? = null): Result<GroupFanOutResult>

    /**
     * Deletes from Navia the keys of the group DIDs whose membership ended before [endedBefore]
     * (`docs/protocols/groups.md`, "Leaving and removal"): groups we left, and groups whose creator removed us.
     *
     * A DID keeps its keys while a `group-leave` or a `group-remove` is still owed from it, and
     * while one of our member rows holds it. Idempotent: a key already gone counts as deleted, and
     * a DID whose keys are recorded as deleted is not touched again. Never opens Navia: a pass that
     * finds it closed stops and leaves the rest for a later one.
     *
     * @return success with how many DIDs had their keys deleted; failure only when a read or
     *   write throws.
     */
    suspend fun deleteKeysOfEndedMemberships(endedBefore: Long): Result<Int>

    /**
     * Leaves [groupId] on this device and tells its other members (`docs/protocols/groups.md`, "Leaving and removal").
     *
     * One transaction, run only for an ACTIVE group we hold our own member record for:
     * - a `group_leave_outbox` row for every current member other than us (`left_at IS NULL`),
     *   carrying the group DID we leave from;
     * - the group's roster queue goes, and so do the invite answers it still owes and the removals
     *   it kept for an unknown creator; its pending outgoing invites become CANCELLED, and every
     *   current member row of the group goes, ours included; the tombstones of members who left
     *   before us stay;
     * - the conversation becomes CLOSED and keeps its history and its participant list.
     *
     * Once that has committed, the closing advertise of the group DID we left is handed to the
     * advertiser and the `group-leave` frames to the socket, even when the caller is cancelled
     * meanwhile; whatever does not go out now waits in the outbox for the reconnect sweep
     * ([resendPendingLeave]). The membership is recorded as ended, and the keys of the group DID
     * we left are deleted once nothing is owed from it any more ([deleteKeysOfEndedMemberships]).
     *
     * With [eraseMine] every queued leave carries `"erase": true`, which asks the members to delete
     * the messages we sent to the group. The flag is stored with each outbox row, so every retry
     * carries it.
     *
     * @return success with the counts of this first delivery once the leave has committed, also
     *   when nothing went out yet; failure when [groupId] is not an ACTIVE group of ours, or when
     *   the transaction failed, in which case nothing changed.
     *
     * The transaction also owes the leave to our other devices ([SentSync]). [heard] is the leave of one
     * of them; one from before we joined is refused, since it meant a membership that is over.
     */
    suspend fun leaveGroup(groupId: String, eraseMine: Boolean = false, heard: HeardAction? = null, successor: String? = null): Result<GroupFanOutResult>

    /**
     * Carries out each leave the user confirmed and the app died in: where the other devices of the account are told before the group
     * is left, one of them may have left it on this device's word, or will. A leave that is running is not touched, nor is a group we
     * joined after the leave. One of a held mailbox waits for that mailbox's link: [from], as in [resendPendingLeave].
     */
    suspend fun finishLeaves(from: String? = null)

    /** Sends the removals and the leave [groupId] still owes, at the turn of a delete whose leave was only stored. */
    suspend fun sendOwedLeave(groupId: String) = Unit

    /**
     * Groups we left whose `group-leave` is still owed to at least one member, oldest queue first.
     */
    suspend fun getGroupsWithPendingLeave(): List<String>

    /** The DIDs of ours that the leave still owed for [groupId] goes from. */
    suspend fun getPendingLeaveDids(groupId: String): List<String>

    /**
     * Replays the leave outbox of [groupId]: a fresh `group-leave` from the group DID we left
     * from to every member still queued. A row goes once its frame has been ACKed by the mediator.
     *
     * @return success with the counts of this attempt; failure only when the queue could not be
     *   read or written.
     */
    suspend fun resendPendingLeave(groupId: String, from: String? = null): Result<GroupFanOutResult>

    /**
     * Sends the group's current roster to every member the roster outbox holds for [groupId].
     *
     * [markInviteAccepted] queues the roster for every other member in the same transaction that
     * adds the new member, so the obligation survives a process death between the accept and this
     * call. This method then delivers that queue. A recipient stays queued until its frame is
     * ACKed by the mediator.
     *
     * @return success once the queue has been worked through. `sent == 0` with `queued > 0` means
     *   nothing went out yet: the socket was down, or every pack or send failed. Failure means we
     *   are not a member of [groupId], in which case the group's queue is dropped, or a Room read
     *   or write on the roster path failed; rows not yet removed stay queued for the reconnect
     *   sweep.
     */
    suspend fun broadcastMemberList(groupId: String): Result<GroupFanOutResult>

    /**
     * Groups whose roster is still queued for at least one recipient, oldest queue first.
     */
    suspend fun getGroupsWithPendingRoster(): List<String>

    /**
     * Replays the roster outbox of [groupId].
     *
     * Sends the group's CURRENT roster under a fresh message id to every member still queued. A
     * queued recipient who is no longer a member drops out of the queue, and the whole queue goes
     * when we are no longer in the group.
     *
     * @return success with the counts of this attempt; failure only when the queue could not be
     *   read or written.
     */
    suspend fun resendPendingRoster(groupId: String, from: String? = null): Result<GroupFanOutResult>
}
