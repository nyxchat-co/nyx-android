package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.GroupRosterOutboxEntity
import com.nyx.nyxchat.data.local.database.mapper.GroupMapper
import com.nyx.nyxchat.data.repository.GroupRepositoryImpl.Companion.GROUP_FLOW_TAG
import com.nyx.nyxchat.domain.control.SystemLine
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.model.GroupMemberLeftReason
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.flow.map

// How GroupRepositoryImpl applies a member roster a group sent.

/**
 * Checks a roster and writes it to the member table, then mirrors it onto the conversation.
 *
 * Two checks gate the write, read in its transaction, so a leave or a removal that commits
 * before it leaves nothing for the roster to write into:
 * - our own membership row is the proof that this group is ours. Without it the roster is for
 *   a group we never joined, or one we left or were removed from, and acting on it would let
 *   any peer materialise a group conversation on this device, or name its members in a closed
 *   one ([RosterOutcome.NotOurGroup]);
 * - the sender has to be somebody we already count as a member, other than us, who has not
 *   left. A roster is the mechanism by which new DIDs become valid message senders, so
 *   accepting one from an unknown DID would let anyone who learns a group id write themselves
 *   into the group ([RosterOutcome.UnknownSender]). With [own] it is the list our main device sent
 *   the group, and the sender is our own row.
 *
 * Naming rules, all of them narrow on purpose — a roster is broadcast by one member but
 * describes everybody:
 * - our own row is never touched; the sender's copy of our name is a stale echo of what we
 *   told them, and `addedAt` is our join time;
 * - a member we already know keeps the name we have, except the sender, who may rename
 *   themselves;
 * - a blank name never overwrites a name we already hold.
 *
 * A member who left is never brought back. The "already known" check reads [GroupMemberDao.getMember],
 * which sees their tombstone, so the entry is skipped like any known member; and the insert is
 * IGNORE, so even a write would leave `left_at` in place. A stale roster from somebody who has
 * not received the `group-leave` yet therefore does not undo it.
 *
 * A new entry whose DID this device already holds outside this group is skipped; the rest of
 * the roster still applies. The DIDs held outside the group are read once for the whole roster
 * ([didsClaimedOutside]), on its first new entry: the roster is built by a peer, and a query per
 * entry inside this transaction would let one frame hold the write lock for as long as its
 * length allows. Only the first [AppConstants.Group.MAX_ROSTER_ENTRIES] entries are applied.
 *
 * The member writes and the participant mirror run in one transaction so a failure halfway
 * through cannot leave the conversation naming a roster the member table disagrees with.
 *
 * The roster also names the group's creator, the entry marked `"admin": true`
 * (`docs/protocols/groups.md`, "Leaving and removal"). It is recorded on our row only when that row records no creator
 * yet ([fillCreatorFromRoster]). Once it is, the members who joined through our invites are
 * queued for our roster, which now marks the creator too: their invite came from us, so ours
 * is the one roster they take the creator from, and the creator spreads down the invite tree
 * of a group joined before it was recorded.
 *
 * When we created the group, every new member is queued for each removal we made in it
 * ([queueOurRemovalsFor]): the roster comes from a member who may not have applied them yet
 * and still lists the members we removed.
 *
 * Once the creator is recorded, the removals kept while it was unknown are settled
 * ([settlePendingRemovals]), after the roster's members are written and mirrored: a member the
 * roster adds and a kept removal names ends up a tombstone, as if the removal had arrived last.
 * One that removes us closes the group, and the participant list keeps the names it has.
 *
 * The caller holds [rosterLock].
 */
internal suspend fun GroupRepositoryImpl.applyMemberRoster(
    groupId: String,
    senderGroupDid: String,
    members: List<GroupMember>,
    lineAt: Long = System.currentTimeMillis(),
    own: Boolean = false,
): RosterOutcome = transaction {
    val ourRow = groupMemberDao.getSelfMember(groupId) ?: return@transaction RosterOutcome.NotOurGroup
    val sender = groupMemberDao.getMember(groupId, senderGroupDid)
    if (sender == null || sender.isSelf != own || sender.leftAt != null) return@transaction RosterOutcome.UnknownSender

    val ourGroupDid = ourRow.groupDid
    val entries = if (members.size > AppConstants.Group.MAX_ROSTER_ENTRIES) {
        Logger.w(GROUP_FLOW_TAG, "Roster has more entries than a group can hold; the excess is dropped")
        members.take(AppConstants.Group.MAX_ROSTER_ENTRIES)
    } else {
        members
    }

    val now = System.currentTimeMillis()
    var claimedOutside: Set<String>? = null
    var skipped = 0
    val added = LinkedHashSet<String>()
    // The roster lists members in the order its sender saw them join: those before our own entry
    // were in the group before us, so only the ones after it are news
    var seenSelf = false
    val joined = ArrayList<String>()

    for (member in entries) {
        if (member.groupDid == ourGroupDid) {
            seenSelf = true
            continue
        }

        val known = groupMemberDao.getMember(groupId, member.groupDid)
        if (known != null) {
            // The sender is a current member (checked above, in this transaction), so a
            // rename never lands on a tombstone. A name the member set with a `profile` frame
            // (a revision above 0) is theirs to change that way only: a roster carries no revision
            val renamesSelf = member.groupDid == senderGroupDid
            if (renamesSelf && member.name.isNotBlank() && known.nameRev == 0L) {
                groupMemberDao.updateMemberName(groupId, member.groupDid, member.name)
            }
            continue
        }

        val claimed = claimedOutside ?: didsClaimedOutside(groupId).also { claimedOutside = it }
        if (member.groupDid in claimed || isFull(groupId)) {
            skipped++
        } else {
            groupMemberDao.insertMember(
                GroupMapper.toMemberEntity(
                    member = member,
                    groupId = groupId,
                    isSelf = false,
                    addedAt = now,
                ),
            )
            // No row held the DID a moment ago, so this insert wrote one; a DID the
            // roster repeats is already known by its second entry
            added += member.groupDid
            if (seenSelf) joined += member.groupDid
            Logger.d(GROUP_FLOW_TAG, "Added a new member")
        }
    }

    if (skipped > 0) {
        Logger.w(GROUP_FLOW_TAG, "Skipped $skipped roster entry(ies) whose group DID is already in use on this device")
    }

    val creatorRecorded = fillCreatorFromRoster(groupId, ourRow, senderGroupDid, entries)
    val rosterOwed = creatorRecorded && queueRosterForOurInvitees(groupId, ourGroupDid, now)
    val removalsOwed = queueOurRemovalsFor(groupId, ourRow, added.toList(), now) > 0
    // A member who joined through somebody else has not been told the group's name; one our main device listed has
    if (added.isNotEmpty() && !own) controlOutbox.get().oweGroupInfo(groupId, added.toList())

    // Mirror the roster onto the conversation so the chat screen can name senders
    updateConversationParticipants(groupId)

    // The admin this roster names, or a member it adds, may already be named by a leave applied before it
    val closedBy = resolveAdmin(groupId, now, lineAt) ?: if (creatorRecorded) settlePendingRemovals(groupId, now) else null
    for (did in joined) {
        val row = groupMemberDao.getMember(groupId, did)
        if (row != null && row.leftAt == null) {
            writeMemberLine(groupId, SystemLine.MemberEvent.JOINED, did, byDid = null, at = lineAt)
        }
    }
    RosterOutcome.Applied(
        RosterApplied(
            ourGroupDid = ourGroupDid,
            added = added.toList(),
            // A closed group owes no roster: its queue went with it
            rosterOwed = rosterOwed && closedBy == null,
            removalsOwed = removalsOwed,
            closedGroupDid = closedBy?.closedGroupDid,
            leaveOwed = closedBy?.leaveOwed == true,
        ),
    )
}

/**
 * How [applyMemberRoster] ended: refused because the group is not ours or the sender is not a
 * current member, both read in its transaction, or applied.
 */
internal sealed interface RosterOutcome {
    data object NotOurGroup : RosterOutcome

    data object UnknownSender : RosterOutcome

    /** A plain class around [RosterApplied], so no DID reaches a log through [toString]. */
    class Applied(val applied: RosterApplied) : RosterOutcome
}

/**
 * What [applyMemberRoster] left owed: our roster for our invitees, removals for new members,
 * and, when a kept removal of us closed the group, the group DID it closed and whether a leave
 * is queued from it. A plain class, so no DID reaches a log through [toString].
 */
internal class RosterApplied(
    val ourGroupDid: String,
    val added: List<String>,
    val rosterOwed: Boolean,
    val removalsOwed: Boolean,
    val closedGroupDid: String? = null,
    val leaveOwed: Boolean = false,
)

/**
 * Records the creator a roster names on [ourRow], inside [applyMemberRoster]'s transaction.
 *
 * The creator decides who may be removed, so a roster names it only where the invite would
 * have: when the roster comes from the member whose invite we accepted ([ourRow]'s
 * `added_by_did`), the one whose invite would have carried `admin_did`. That covers an invite
 * from an older client, or from an inviter who did not know the creator yet, and a group joined
 * before the creator was recorded at all. A creator already recorded is replaced only by their own
 * leave ([resolveAdmin]), and the entry has to name exactly one member of the group other than us,
 * here or gone by leaving.
 *
 * @return whether the creator was recorded now
 */
internal suspend fun GroupRepositoryImpl.fillCreatorFromRoster(
    groupId: String,
    ourRow: GroupMemberEntity,
    senderGroupDid: String,
    entries: List<GroupMember>,
): Boolean {
    if (ourRow.adminDid != null || ourRow.addedByDid != senderGroupDid) return false
    val creatorDid = entries.filter { it.isAdmin }.map { it.groupDid }.distinct().singleOrNull() ?: return false
    val creator = groupMemberDao.getMember(groupId, creatorDid) ?: return false
    // One who has left since is recorded too: their leave may name who took over ([resolveAdmin])
    if (creator.isSelf || (creator.leftAt != null && creator.leftReason != GroupMemberLeftReason.LEFT.name)) return false
    if (groupMemberDao.fillAdminDid(groupId, creatorDid) == 0) return false
    Logger.i(GROUP_FLOW_TAG, "Recorded the group's creator from the roster of the member we joined through")
    return true
}

/**
 * Queues our roster for the current members who joined through our invites in [groupId],
 * inside the transaction that recorded the creator ([fillCreatorFromRoster]). The caller
 * holds [rosterLock].
 *
 * @return whether anybody was queued
 */
internal suspend fun GroupRepositoryImpl.queueRosterForOurInvitees(groupId: String, ourGroupDid: String, queuedAt: Long): Boolean {
    val invitees = groupMemberDao.getOtherMemberDidsAddedBy(groupId, ourGroupDid)
    if (invitees.isEmpty()) return false
    groupRosterOutboxDao.enqueue(
        invitees.map { recipientDid ->
            GroupRosterOutboxEntity(groupId = groupId, recipientDid = recipientDid, queuedAt = queuedAt)
        },
    )
    Logger.i(GROUP_FLOW_TAG, "Queued our roster for ${invitees.size} member(s) who joined through us, to name the creator")
    return true
}
