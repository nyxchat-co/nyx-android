package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Query

/** The ring keys members' DIDs handed us, one per group and DID. */
@Dao
interface GroupRingKeyDao {

    /** Keeps [key] for [did] in [groupId] unless a key with an [n] as high or higher is already there. */
    @Query(
        "INSERT INTO group_ring_keys (group_id, did, `key`, n) VALUES (:groupId, :did, :key, :n) " +
            "ON CONFLICT(group_id, did) DO UPDATE SET `key` = excluded.`key`, n = excluded.n WHERE group_ring_keys.n IS NULL OR excluded.n > group_ring_keys.n",
    )
    suspend fun store(groupId: String, did: String, key: ByteArray, n: Long)

    /** The key of [did] while it is a current member of [groupId] or a live device of one; null otherwise. */
    @Query(
        "SELECT `key` FROM group_ring_keys WHERE group_id = :groupId AND did = :did AND did IN (" +
            "SELECT group_did FROM group_members WHERE group_id = :groupId AND left_at IS NULL " +
            "UNION SELECT d.device_did FROM devices d JOIN group_members m ON d.root_did = m.group_did " +
            "WHERE m.group_id = :groupId AND m.left_at IS NULL AND d.retired_at IS NULL)",
    )
    suspend fun keyOf(groupId: String, did: String): ByteArray?

    /** Forgets the keys of DIDs that left [groupId]'s roster: a member gone, or a device of one unlinked. */
    @Query(
        "DELETE FROM group_ring_keys WHERE group_id = :groupId AND did NOT IN (" +
            "SELECT group_did FROM group_members WHERE group_id = :groupId AND left_at IS NULL " +
            "UNION SELECT d.device_did FROM devices d JOIN group_members m ON d.root_did = m.group_did " +
            "WHERE m.group_id = :groupId AND m.left_at IS NULL AND d.retired_at IS NULL)",
    )
    suspend fun prune(groupId: String)
}
