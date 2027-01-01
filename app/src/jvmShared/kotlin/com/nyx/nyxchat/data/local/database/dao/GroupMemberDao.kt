package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import kotlinx.coroutines.flow.Flow

/**
 * Data Access Object for group member operations.
 *
 * Manages group membership - each member has a unique group DID per group.
 * Used for routing messages to all group members.
 *
 * A member who left, or was removed, keeps their row with `left_at` set, as a tombstone
 * (`docs/protocols/groups.md`, "Leaving and removal").
 * Routing, sending and the member list read only rows with `left_at IS NULL`. The DID-occupancy
 * checks ([findMemberByGroupDid], [isGroupDidUsedOutside], [getGroupDidsOutside]) and [getMember]
 * still see tombstones, so a DID that left is never valid anywhere on the device again and a
 * roster never brings it back.
 */
@Dao
interface GroupMemberDao {

    /**
     * Insert a new group member, keeping any row that already holds the same groupId + groupDid.
     *
     * An existing row is never deleted or rewritten: its name, `is_self` flag and `added_at` stay
     * exactly as they are. A REPLACE here would let a roster or an accept that names a DID we
     * already hold turn our own membership row into somebody else's, or rewrite a member's join
     * time. Renames go through [updateMemberName].
     *
     * @return the new row id, or -1 when the (groupId, groupDid) row already exists
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMember(member: GroupMemberEntity): Long

    /**
     * Get the current members of a group, members who left excluded.
     * Returns Flow for reactive updates.
     */
    @Query("SELECT * FROM group_members WHERE group_id = :groupId AND left_at IS NULL ORDER BY added_at ASC")
    fun getMembersForGroup(groupId: String): Flow<List<GroupMemberEntity>>

    /**
     * Every row of a group, members who left included, in join order.
     *
     * For naming the senders of the group's messages: a member who left keeps the name their old
     * messages are signed with.
     */
    @Query("SELECT * FROM group_members WHERE group_id = :groupId ORDER BY added_at ASC")
    fun getMembersIncludingLeft(groupId: String): Flow<List<GroupMemberEntity>>

    /**
     * The rows of members who left, across every group.
     *
     * For naming the senders of old messages outside the chat screen, in the chat-list preview and
     * in message search: a member who left is no longer one of the conversation's participants.
     */
    @Query("SELECT * FROM group_members WHERE left_at IS NOT NULL")
    fun getLeftMembers(): Flow<List<GroupMemberEntity>>

    /**
     * Every row of a group (snapshot), members who left included: the rows a contact's group DID
     * is looked up in to tell a current member from one whose membership ended.
     */
    @Query("SELECT * FROM group_members WHERE group_id = :groupId")
    suspend fun getAllRowsForGroup(groupId: String): List<GroupMemberEntity>

    /**
     * Get the current members of a group (snapshot), members who left excluded.
     *
     * The roster we send and the conversation's participants are built from this.
     */
    @Query("SELECT * FROM group_members WHERE group_id = :groupId AND left_at IS NULL ORDER BY added_at ASC")
    suspend fun getMembersForGroupSnapshot(groupId: String): List<GroupMemberEntity>

    /**
     * Get member by group DID within a group, a member who left included.
     *
     * A row with `left_at` set is a tombstone: a caller that needs a current member checks it.
     */
    @Query("SELECT * FROM group_members WHERE group_id = :groupId AND group_did = :groupDid")
    suspend fun getMember(groupId: String, groupDid: String): GroupMemberEntity?

    /**
     * Find another member's row by their group DID, across every group we are in.
     *
     * Excludes our own self rows (`is_self = 1`): it answers "does some other member use this DID".
     * The schema does not make `group_did` unique, so more than one row can match and this returns
     * an arbitrary one of them. Uniqueness is enforced by the repository when it writes a member,
     * not here. Inbound routing therefore reads [findAllRowsByGroupDid] and fails closed on
     * ambiguity; this is only a "is the DID spoken for" check.
     *
     * A member who left still counts: their DID stays spoken for.
     *
     * Its one caller, `WhistleRepositoryImpl.isDidAlreadyInUse`, still refuses our own group DIDs,
     * because it also searches every conversation's participants, and each of our self rows is
     * listed there: `createGroup` writes the self row together with a group conversation that
     * names it, `acceptIncomingInvite` writes both in one transaction and mirrors the member table
     * onto the conversation, and deleting a group conversation deletes its member rows in the same
     * transaction. The member table is what that check needs for other members' DIDs.
     */
    @Query("SELECT * FROM group_members WHERE group_did = :groupDid AND is_self = 0 LIMIT 1")
    suspend fun findMemberByGroupDid(groupDid: String): GroupMemberEntity?

    /**
     * Every current row carrying [groupDid], in every group, our own self rows included, members
     * who left excluded.
     *
     * Inbound routing maps a sender's group DID back to its group with this, and needs every row
     * to see whether that mapping is ambiguous. A member who left resolves to no group, so their
     * frames are dropped like a stranger's.
     */
    @Query("SELECT * FROM group_members WHERE group_did = :groupDid AND left_at IS NULL")
    suspend fun findAllRowsByGroupDid(groupDid: String): List<GroupMemberEntity>

    /** The groups we are in where somebody who left named an admin: the only ones whose admin may still have to be looked for. */
    @Query(
        "SELECT DISTINCT us.group_id FROM group_members us JOIN group_members gone ON gone.group_id = us.group_id " +
            "WHERE us.is_self = 1 AND us.left_at IS NULL AND us.admin_did IS NOT NULL AND gone.left_reason = 'LEFT' AND gone.admin_did != gone.group_did",
    )
    suspend fun getGroupsNamingAnAdmin(): List<String>

    /**
     * Whether any group other than [groupId] already has a row for [groupDid], our own self rows
     * and members who left included.
     *
     * A group DID belongs to exactly one group. A roster entry, an accept or an invite naming a DID
     * that another group already holds would make inbound routing by `from` ambiguous.
     */
    @Query("SELECT COUNT(*) > 0 FROM group_members WHERE group_did = :groupDid AND group_id != :groupId")
    suspend fun isGroupDidUsedOutside(groupDid: String, groupId: String): Boolean

    /**
     * Every group DID that a group other than [groupId] has a row for, our own self rows and
     * members who left included.
     *
     * The set form of [isGroupDidUsedOutside], for a roster that checks all of its new entries in
     * one read instead of one query per entry.
     */
    @Query("SELECT DISTINCT group_did FROM group_members WHERE group_id != :groupId")
    suspend fun getGroupDidsOutside(groupId: String): List<String>

    /**
     * Get our own membership record for a group.
     */
    @Query("SELECT * FROM group_members WHERE group_id = :groupId AND is_self = 1")
    suspend fun getSelfMember(groupId: String): GroupMemberEntity?

    /**
     * Get our group DID for a specific group.
     */
    @Query("SELECT group_did FROM group_members WHERE group_id = :groupId AND is_self = 1")
    suspend fun getOurGroupDid(groupId: String): String?

    /**
     * The group DID of [groupId]'s creator, as our own row records it (`docs/protocols/groups.md`, "Leaving and removal");
     * null when we are not in the group or do not know who created it.
     */
    @Query("SELECT admin_did FROM group_members WHERE group_id = :groupId AND is_self = 1")
    suspend fun getAdminDid(groupId: String): String?

    /**
     * Record [adminDid] as [groupId]'s creator on our own row, when the row records none yet. A
     * creator once recorded is never replaced.
     *
     * @return the number of rows changed (0 or 1)
     */
    @Query("UPDATE group_members SET admin_did = :adminDid WHERE group_id = :groupId AND is_self = 1 AND admin_did IS NULL")
    suspend fun fillAdminDid(groupId: String, adminDid: String): Int

    /**
     * Get all other current members (not self, not left) for sending messages.
     */
    @Query("SELECT * FROM group_members WHERE group_id = :groupId AND is_self = 0 AND left_at IS NULL")
    suspend fun getOtherMembers(groupId: String): List<GroupMemberEntity>

    /**
     * Get all group DIDs of other current members (not self, not left) for message routing.
     */
    @Query("SELECT group_did FROM group_members WHERE group_id = :groupId AND is_self = 0 AND left_at IS NULL")
    suspend fun getOtherMemberDids(groupId: String): List<String>

    /**
     * The group DIDs of the other current members of [groupId] who joined after [writtenAt], each
     * through no invite of ours that was out by then: a message written at that time is not theirs.
     */
    @Query(
        "SELECT m.group_did FROM group_members m " +
            "WHERE m.group_id = :groupId AND m.is_self = 0 AND m.left_at IS NULL AND m.added_at > :writtenAt " +
            "AND NOT EXISTS (SELECT 1 FROM group_invites i WHERE i.group_id = m.group_id " +
            "AND i.accepter_group_did = m.group_did AND i.created_at <= :writtenAt)",
    )
    suspend fun getOtherMemberDidsJoinedAfter(groupId: String, writtenAt: Long): List<String>

    /**
     * The group DIDs of the current members of [groupId] who joined through the invite of
     * [addedByDid] (`added_by_did`), members who left excluded.
     *
     * With one of our own group DIDs: the members who accepted our invites there, whom nobody but
     * us may have told the rest of the group about yet.
     */
    @Query(
        "SELECT group_did FROM group_members " +
            "WHERE group_id = :groupId AND is_self = 0 AND left_at IS NULL AND added_by_did = :addedByDid",
    )
    suspend fun getOtherMemberDidsAddedBy(groupId: String, addedByDid: String): List<String>

    /**
     * The group DIDs of the members of [groupId] whose row is the tombstone of a removal
     * (`left_reason` `REMOVED`, `docs/protocols/groups.md`, "Leaving and removal").
     */
    @Query("SELECT group_did FROM group_members WHERE group_id = :groupId AND is_self = 0 AND left_at IS NOT NULL AND left_reason = 'REMOVED'")
    suspend fun getRemovedMemberDids(groupId: String): List<String>

    /**
     * Count the current members of a group, members who left excluded.
     */
    @Query("SELECT COUNT(*) FROM group_members WHERE group_id = :groupId AND left_at IS NULL")
    suspend fun getMemberCount(groupId: String): Int

    /**
     * Check if a DID is a current member of a group; a member who left is not.
     */
    @Query("SELECT COUNT(*) > 0 FROM group_members WHERE group_id = :groupId AND group_did = :groupDid AND left_at IS NULL")
    suspend fun isMember(groupId: String, groupDid: String): Boolean

    /**
     * Turn another member's row into a tombstone: set when they left and why.
     *
     * Touches only a current member's row other than ours, so a second leave for the same member
     * keeps the first `left_at`.
     *
     * @return the number of rows changed (0 or 1)
     */
    @Query(
        "UPDATE group_members SET left_at = :leftAt, left_reason = :reason, admin_did = NULL " +
            "WHERE group_id = :groupId AND group_did = :groupDid AND is_self = 0 AND left_at IS NULL",
    )
    suspend fun markLeft(groupId: String, groupDid: String, leftAt: Long, reason: String): Int

    /** Whether our row of the group DID [ourDid] records [did] as the group's admin. */
    @Query("SELECT EXISTS(SELECT 1 FROM group_members WHERE group_did = :ourDid AND is_self = 1 AND admin_did = :did)")
    suspend fun recordsAsAdmin(ourDid: String, did: String): Boolean

    /**
     * Records on the row of the current member [did] that they know us as the admin of the group we speak in as [ourDid]:
     * they run a build that can take it over. Nothing is written where we are not the admin, or where the row says so already.
     */
    @Query(
        "UPDATE group_members SET admin_did = :ourDid WHERE group_did = :did AND is_self = 0 AND left_at IS NULL AND admin_did IS NOT :ourDid " +
            "AND group_id = (SELECT group_id FROM group_members WHERE group_did = :ourDid AND is_self = 1 AND admin_did = group_did)",
    )
    suspend fun markKnowsUsAdmin(ourDid: String, did: String): Int

    /** The members of every group who left before [before]. */
    @Query("SELECT * FROM group_members WHERE is_self = 0 AND left_reason = 'LEFT' AND left_at < :before")
    suspend fun getLeftBefore(before: Long): List<GroupMemberEntity>

    /**
     * Records on the tombstone of a member who left who they named as the next admin, their own DID where they named nobody; the
     * first word stays, and none is taken for one who left before [leftSince]. Only a leaver's own phone has a say, and whether a
     * name counts is decided from our own row.
     */
    @Query(
        "UPDATE group_members SET admin_did = :named " +
            "WHERE group_id = :groupId AND group_did = :groupDid AND is_self = 0 AND left_reason = 'LEFT' AND admin_did IS NULL AND left_at >= :leftSince",
    )
    suspend fun nameSuccessor(groupId: String, groupDid: String, named: String, leftSince: Long): Int

    /**
     * Delete all members for a group, tombstones included.
     * Used when deleting a group.
     */
    @Query("DELETE FROM group_members WHERE group_id = :groupId")
    suspend fun deleteAllMembersForGroup(groupId: String)

    /**
     * Delete the current members of a group, our own row included, and keep the tombstones of
     * members who left.
     *
     * Used when we leave a group: a tombstone is what still names a member who left before us
     * (they are no longer one of the conversation's participants) and what keeps their DID
     * spoken for on this device.
     */
    @Query("DELETE FROM group_members WHERE group_id = :groupId AND left_at IS NULL")
    suspend fun deleteCurrentMembersForGroup(groupId: String)

    /**
     * Delete a specific member by group DID.
     */
    @Query("DELETE FROM group_members WHERE group_id = :groupId AND group_did = :groupDid")
    suspend fun deleteMemberByDid(groupId: String, groupDid: String)

    /**
     * Get all groups where we are a member.
     */
    @Query("SELECT DISTINCT group_id FROM group_members WHERE is_self = 1")
    suspend fun getOurGroups(): List<String>

    /**
     * Our own group DID in every group we are in: the DIDs the mediator routes group traffic to
     * this device on.
     */
    @Query("SELECT group_did FROM group_members WHERE is_self = 1")
    suspend fun getAllOurGroupDids(): List<String>

    /**
     * Update member display name (when receiving updated member info).
     */
    @Query("UPDATE group_members SET display_name = :displayName WHERE group_id = :groupId AND group_did = :groupDid")
    suspend fun updateMemberName(groupId: String, groupDid: String, displayName: String)

    /** Sets a member's name and the revision it was set at. */
    @Query("UPDATE group_members SET display_name = :displayName, name_rev = :rev WHERE group_id = :groupId AND group_did = :groupDid")
    suspend fun setMemberName(groupId: String, groupDid: String, displayName: String, rev: Long)

    /** Sets our name on our own row in every group, so a roster we send carries it. */
    @Query("UPDATE group_members SET display_name = :displayName WHERE is_self = 1")
    suspend fun setOurName(displayName: String)

    /**
     * The group whose own member row carries [groupDid]: the group a frame addressed to that DID
     * belongs to. Null when none of our current rows has it.
     */
    @Query("SELECT group_id FROM group_members WHERE group_did = :groupDid AND is_self = 1 AND left_at IS NULL LIMIT 1")
    suspend fun findGroupIdByOurDid(groupDid: String): String?

    /** Gives the row of [from] in [groupId] the DID [to]: a member who moved to a new group DID. */
    @Query("UPDATE group_members SET group_did = :to WHERE group_id = :groupId AND group_did = :from")
    suspend fun renameMemberDid(groupId: String, from: String, to: String): Int

    /** Points the rows that name [from] as who added them at [to]. */
    @Query("UPDATE group_members SET added_by_did = :to WHERE group_id = :groupId AND added_by_did = :from")
    suspend fun repointAddedBy(groupId: String, from: String, to: String): Int

    /** Points our row's record of the group's creator at [to] when it is [from]. */
    @Query("UPDATE group_members SET admin_did = :to WHERE group_id = :groupId AND is_self = 1 AND admin_did = :from")
    suspend fun repointAdmin(groupId: String, from: String, to: String): Int

    /** Ends the current row of [from] as a member who moved to [to], when [to] already has a row of its own in the group. */
    @Query(
        "UPDATE group_members SET left_at = :at, left_reason = 'MOVED', moved_to = :to " +
            "WHERE group_id = :groupId AND group_did = :from AND is_self = 0 AND left_at IS NULL",
    )
    suspend fun retireInto(groupId: String, from: String, to: String, at: Long): Int

    /** Points the invites of ours that name [from] as who accepted at [to]. */
    @Query("UPDATE group_invites SET accepter_group_did = :to WHERE group_id = :groupId AND accepter_group_did = :from")
    suspend fun repointAccepter(groupId: String, from: String, to: String): Int

    /** Points the invites we received that name [from] as the inviter at [to]. */
    @Query("UPDATE incoming_group_invites SET inviter_group_did = :to WHERE group_id = :groupId AND inviter_group_did = :from")
    suspend fun repointInviter(groupId: String, from: String, to: String): Int
}
