package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import com.nyx.nyxchat.data.local.database.entity.GroupRingKeyEntity
import kotlinx.coroutines.flow.Flow

/** The ring keys of a group's DIDs, our own and those members handed us, and what each was sent of ours. */
@Dao
interface GroupRingKeyDao {

    /**
     * Keeps [key] for [did] in [groupId] unless a key with an [n] as high or higher is already there. The first one taken owes the
     * DID ours again, as an app too old to have a key of its own dropped the one it was sent. That is a `sent_n` of 0, which no key has:
     * the row still says that the DID may hold ours, so a member that leaves meanwhile has it made anew. A later one owes nothing: a
     * member could send one after another to see when this phone answers.
     */
    @Query(
        "INSERT INTO group_ring_keys (group_id, did, `key`, n) VALUES (:groupId, :did, :key, :n) " +
            "ON CONFLICT(group_id, did) DO UPDATE SET `key` = excluded.`key`, n = excluded.n, " +
            "sent_n = CASE WHEN group_ring_keys.sent_n IS NULL THEN NULL WHEN group_ring_keys.n IS NULL THEN 0 ELSE group_ring_keys.sent_n END " +
            "WHERE group_ring_keys.n IS NULL OR excluded.n > group_ring_keys.n",
    )
    suspend fun store(groupId: String, did: String, key: ByteArray, n: Long)

    /** Drops the number of a key of [did] that is above [highest], so that the next key stands over it. */
    @Query("UPDATE group_ring_keys SET n = 0 WHERE group_id = :groupId AND did = :did AND n > :highest")
    suspend fun forgetAhead(groupId: String, did: String, highest: Long)

    /** The key of [did] while it is a current member of [groupId] or a live device of one; null otherwise. */
    @Query(
        "SELECT `key` FROM group_ring_keys WHERE group_id = :groupId AND did = :did AND did IN (" +
            "SELECT group_did FROM group_members WHERE group_id = :groupId AND left_at IS NULL " +
            "UNION SELECT d.device_did FROM devices d JOIN group_members m ON d.root_did = m.group_did " +
            "WHERE m.group_id = :groupId AND m.left_at IS NULL AND d.retired_at IS NULL)",
    )
    suspend fun keyOf(groupId: String, did: String): ByteArray?

    /**
     * Forgets the keys of DIDs that left [groupId]'s roster: a member gone, or a device of one unlinked. A row that was sent our key
     * stays until the reconcile has made a new one, which it does because of that row.
     */
    @Query(
        "DELETE FROM group_ring_keys WHERE group_id = :groupId AND sent_n IS NULL AND did NOT IN (" +
            "SELECT group_did FROM group_members WHERE group_id = :groupId AND left_at IS NULL " +
            "UNION SELECT d.device_did FROM devices d JOIN group_members m ON d.root_did = m.group_did " +
            "WHERE m.group_id = :groupId AND m.left_at IS NULL AND d.retired_at IS NULL)",
    )
    suspend fun prune(groupId: String)

    @Query("SELECT * FROM group_ring_keys WHERE group_id = :groupId")
    suspend fun rows(groupId: String): List<GroupRingKeyEntity>

    /** Writes our new key in [groupId] under our DID [did]; every other DID is owed it again. */
    @Transaction
    suspend fun renew(groupId: String, did: String, key: ByteArray, n: Long) {
        forgetSent(groupId)
        store(groupId, did, key, n)
    }

    @Query("UPDATE group_ring_keys SET sent_n = NULL WHERE group_id = :groupId")
    suspend fun forgetSent(groupId: String)

    /** Our key of [n] was queued to [did]. */
    @Query("INSERT INTO group_ring_keys (group_id, did, sent_n) VALUES (:groupId, :did, :n) ON CONFLICT(group_id, did) DO UPDATE SET sent_n = excluded.sent_n")
    suspend fun markSent(groupId: String, did: String, n: Long)

    /** What was queued to [did] was refused: it is owed again. Not NULL, as [did] may hold our key from before, and its leaving has to show. */
    @Query("UPDATE group_ring_keys SET sent_n = 0 WHERE group_id = :groupId AND did = :did")
    suspend fun markUnsent(groupId: String, did: String)

    /** Our key in [groupId] goes on under [n]; who was sent it stays noted. */
    @Query("UPDATE group_ring_keys SET n = :n WHERE group_id = :groupId AND did = :did")
    suspend fun renumber(groupId: String, did: String, n: Long)

    /** Whether a linked device of ours was ever listed under [root], one unlinked since included. */
    @Query("SELECT EXISTS(SELECT 1 FROM devices WHERE root_did = :root AND this_device = 0)")
    suspend fun hadDevices(root: String): Boolean

    /** When the `n` of our key in [groupId] is next to be raised, or null before the first draw. */
    @Query("SELECT rev FROM sync_revs WHERE scope = 'ring-key:' || :groupId")
    suspend fun raiseDue(groupId: String): Long?

    @Query("INSERT OR REPLACE INTO sync_revs (scope, rev) VALUES ('ring-key:' || :groupId, :due)")
    suspend fun setRaiseDue(groupId: String, due: Long)

    /** Since when [groupId] has waited for a raise that went to another group, or null. */
    @Query("SELECT rev FROM sync_revs WHERE scope = 'ring-key-wait:' || :groupId")
    suspend fun raiseWaiting(groupId: String): Long?

    @Query("INSERT OR REPLACE INTO sync_revs (scope, rev) VALUES ('ring-key-wait:' || :groupId, :since)")
    suspend fun setRaiseWaiting(groupId: String, since: Long)

    @Query("DELETE FROM sync_revs WHERE scope = 'ring-key-wait:' || :groupId")
    suspend fun dropRaiseWaiting(groupId: String)

    /** When the account last raised the `n` of a group's key, or null before the first raise. */
    @Query("SELECT rev FROM sync_revs WHERE scope = 'ring-key-last'")
    suspend fun lastRaise(): Long?

    @Query("INSERT OR REPLACE INTO sync_revs (scope, rev) VALUES ('ring-key-last', :at)")
    suspend fun setLastRaise(at: Long)

    /** [did] has a new session with us, so what it was sent before may never have been read. Returns how many groups owe it our key again. */
    @Query("UPDATE group_ring_keys SET sent_n = NULL WHERE did = :did AND sent_n IS NOT NULL")
    suspend fun clearSent(did: String): Int

    @Query("DELETE FROM group_ring_keys WHERE group_id = :groupId AND did IN (:dids)")
    suspend fun delete(groupId: String, dids: List<String>)

    /** Takes our own keys back, a linked device's under its own DIDs, while their `n` stays, so the next one is above it. Returns how many groups had one. */
    @Query(
        "UPDATE group_ring_keys SET `key` = NULL WHERE `key` IS NOT NULL AND did IN (" +
            "SELECT group_did FROM group_members WHERE is_self = 1 UNION SELECT device_did FROM devices WHERE this_device = 1)",
    )
    suspend fun withdraw(): Int

    /** A line for each DID that is owed our key again since it handed us its first one. */
    @Query("SELECT group_id || ' ' || did FROM group_ring_keys WHERE sent_n = 0 ORDER BY 1")
    fun observeOwedAgain(): Flow<List<String>>

    /** A line for each current member of a group and each device a member's list names, after any of them changed: what the recipients of a group's frames are made of. */
    @Query(
        "SELECT group_id || ' ' || group_did FROM group_members WHERE left_at IS NULL " +
            "UNION ALL SELECT root_did || ' ' || device_did || ' ' || IFNULL(retired_at, '') FROM devices ORDER BY 1",
    )
    fun observeRosters(): Flow<List<String>>
}
