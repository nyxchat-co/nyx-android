package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.nyx.nyxchat.data.local.database.SYNC_COPY
import com.nyx.nyxchat.data.local.database.SYNC_PASSING
import com.nyx.nyxchat.data.local.database.SYNC_RELAYED_DELETE
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceListEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.PendingUnlinkEntity
import com.nyx.nyxchat.data.local.database.entity.SpareInEntity
import com.nyx.nyxchat.data.local.database.entity.SpareOutEntity
import com.nyx.nyxchat.data.local.database.entity.SyncOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.SyncRevEntity
import com.nyx.nyxchat.domain.model.Conversation

/** A chat that has items queued for a device, and the id of the oldest of them. */
data class WaitingChat(val conv: String, val oldest: Long)

/** What one queued item counts for under the caps; [sender] is who wrote a relayed delete. */
data class QueuedSize(val id: Long, val sender: String?, val bytes: Long)

/** DAO of the multi-device tables: device lists, devices, spare bundles, own devices and the sync outbox. */
@Dao
abstract class DeviceDao {

    @Query("SELECT * FROM device_lists WHERE root_did = :rootDid")
    abstract suspend fun getList(rootDid: String): DeviceListEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putList(list: DeviceListEntity)

    /** Every live device DID and every list tag: a new value means the devices of some account changed. */
    @Query("SELECT device_did FROM devices WHERE retired_at IS NULL UNION ALL SELECT tag FROM device_lists")
    abstract fun observeListState(): kotlinx.coroutines.flow.Flow<List<String>>

    @Query("SELECT * FROM devices WHERE device_did = :deviceDid")
    abstract suspend fun getDevice(deviceDid: String): DeviceEntity?

    @Query("SELECT * FROM devices WHERE root_did = :rootDid AND retired_at IS NULL AND this_device = 0 ORDER BY device_did")
    abstract suspend fun linkedDevicesOf(rootDid: String): List<DeviceEntity>

    @Query("SELECT * FROM devices WHERE root_did IN (:rootDids) AND retired_at IS NULL AND this_device = 0 ORDER BY root_did, device_did")
    abstract suspend fun linkedDevicesOfAll(rootDids: List<String>): List<DeviceEntity>

    @Query("SELECT * FROM devices WHERE root_did = :rootDid AND retired_at IS NOT NULL")
    abstract suspend fun retiredOf(rootDid: String): List<DeviceEntity>

    @Query("SELECT device_did FROM devices WHERE root_did = :rootDid AND this_device = 1")
    abstract suspend fun thisDeviceOf(rootDid: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putDevice(device: DeviceEntity)

    /** Files every device row of the root [old], retired ones too, under [new]: the root moved to a new DID. */
    @Query("UPDATE devices SET root_did = :new WHERE root_did = :old")
    abstract suspend fun moveDevices(old: String, new: String): Int

    @Query("DELETE FROM device_lists WHERE root_did = :rootDid")
    abstract suspend fun deleteList(rootDid: String): Int

    @Query("DELETE FROM devices WHERE device_did = :deviceDid")
    abstract suspend fun deleteDevice(deviceDid: String): Int

    @Query("UPDATE devices SET retired_at = :at WHERE device_did = :deviceDid AND retired_at IS NULL")
    abstract suspend fun retireDevice(deviceDid: String, at: Long): Int

    @Query("SELECT * FROM own_devices ORDER BY id")
    abstract suspend fun ownDevices(): List<OwnDeviceEntity>

    @Query("SELECT * FROM own_devices ORDER BY id")
    abstract fun observeOwnDevices(): kotlinx.coroutines.flow.Flow<List<OwnDeviceEntity>>

    @Query("SELECT COUNT(*) FROM own_devices WHERE main = 1")
    abstract suspend fun mainDeviceCount(): Int

    /** Whether this install is the main device: it has no row naming another device as main. */
    suspend fun isMain(): Boolean = mainDeviceCount() == 0

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putOwnDevice(device: OwnDeviceEntity)

    @Query("UPDATE own_devices SET name = :name, platform = :platform WHERE id = :id AND name = ''")
    abstract suspend fun nameOwnDevice(id: String, name: String, platform: String): Int

    @Query("SELECT * FROM spares_in WHERE our_did = :ourDid AND owner_did = :ownerDid")
    abstract suspend fun getSpareIn(ourDid: String, ownerDid: String): SpareInEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putSpareIn(spare: SpareInEntity)

    @Query("DELETE FROM spares_in WHERE our_did = :ourDid AND owner_did = :ownerDid")
    abstract suspend fun deleteSpareIn(ourDid: String, ownerDid: String): Int

    /** The spare [ownerDid] parked with [ourDid], removed as it is read: a one-time key is spent once. */
    @Transaction
    open suspend fun takeSpareIn(ourDid: String, ownerDid: String): SpareInEntity? = getSpareIn(ourDid, ownerDid)?.also { deleteSpareIn(ourDid, ownerDid) }

    @Query("SELECT * FROM spares_out WHERE our_did = :ourDid AND peer_root_did = :peerRootDid")
    abstract suspend fun getSpareOut(ourDid: String, peerRootDid: String): SpareOutEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putSpareOut(spare: SpareOutEntity)

    @Query("DELETE FROM spares_out WHERE our_did = :ourDid AND peer_root_did = :peerRootDid")
    abstract suspend fun deleteSpareOut(ourDid: String, peerRootDid: String): Int

    @Insert
    abstract suspend fun enqueueSync(item: SyncOutboxEntity): Long

    /**
     * [enqueueSync] of an item of the chat [conversationId] that, in the same write, drops the oldest past [maxItems] or
     * [maxBytes]: our copies of the chat together, the relayed deletes for each sender alone. A relayed delete that took
     * something away here goes last. What this account asks for itself is neither counted nor dropped.
     */
    @Transaction
    open suspend fun enqueueSyncCapped(row: SyncOutboxEntity, conversationId: String, maxItems: Int, maxBytes: Long) {
        enqueueSync(row)
        val deletes = relayedDeleteSizes(row.ownDeviceId, conversationId).groupBy { it.sender }.values
        for (newestFirst in listOf(copySizes(row.ownDeviceId, conversationId)) + deletes) {
            var bytes = 0L
            val kept = newestFirst.takeWhile {
                bytes += it.bytes
                bytes <= maxBytes
            }.take(maxItems).size
            newestFirst.drop(kept).forEach { removeSyncItem(it.id) }
        }
    }

    @Query(
        "SELECT id, NULL AS sender, LENGTH(CAST(item AS BLOB)) AS bytes FROM sync_outbox " +
            "WHERE own_device_id = :ownDeviceId AND $SYNC_COPY AND json_extract(item, '$.conv') = :conversationId ORDER BY id DESC",
    )
    abstract suspend fun copySizes(ownDeviceId: String, conversationId: String): List<QueuedSize>

    @Query(
        "SELECT id, json_extract(item, '$.from') AS sender, LENGTH(CAST(item AS BLOB)) AS bytes FROM sync_outbox " +
            "WHERE own_device_id = :ownDeviceId AND $SYNC_RELAYED_DELETE AND json_extract(item, '$.conv') = :conversationId " +
            "ORDER BY json_extract(item, '$.held') IS NULL, id DESC",
    )
    abstract suspend fun relayedDeleteSizes(ownDeviceId: String, conversationId: String): List<QueuedSize>

    /** A copy, or a relayed delete, that has waited since before [before] is not kept any longer ([SYNC_PASSING]). */
    @Query("DELETE FROM sync_outbox WHERE $SYNC_PASSING AND queued_at < :before")
    abstract suspend fun removeSyncCopiesBefore(before: Long): Int

    /** The state of a chat that is gone here is given up as a copy is, after the same wait. */
    @Query(
        "DELETE FROM sync_outbox WHERE queued_at < :before AND json_extract(item, '$.t') IN ('conv', 'read', 'local-delete') " +
            "AND json_extract(item, '$.conv') <> '${Conversation.NOTE_TO_SELF_SYNC_ID}' AND json_extract(item, '$.conv') NOT IN (SELECT id FROM conversations)",
    )
    abstract suspend fun removeSyncStateOfGoneChatsBefore(before: Long): Int

    @Query("SELECT * FROM sync_outbox WHERE own_device_id = :ownDeviceId ORDER BY id")
    abstract suspend fun syncItemsOf(ownDeviceId: String): List<SyncOutboxEntity>

    @Query("DELETE FROM sync_outbox WHERE id = :id")
    abstract suspend fun removeSyncItem(id: Long): Int

    /** The chats [ownDeviceId] has items queued for, without the items: a chat that waits for its mailbox may hold many. */
    @Query(
        "SELECT json_extract(item, '$.conv') AS conv, MIN(id) AS oldest FROM sync_outbox " +
            "WHERE own_device_id = :ownDeviceId AND json_extract(item, '$.conv') IS NOT NULL GROUP BY json_extract(item, '$.conv')",
    )
    abstract suspend fun waitingChats(ownDeviceId: String): List<WaitingChat>

    @Query("SELECT * FROM sync_outbox WHERE own_device_id = :ownDeviceId AND json_extract(item, '$.conv') = :conversationId ORDER BY id")
    abstract suspend fun syncItemsIn(ownDeviceId: String, conversationId: String): List<SyncOutboxEntity>

    @Query("SELECT * FROM sync_outbox WHERE own_device_id = :ownDeviceId AND json_extract(item, '$.conv') IS NULL ORDER BY id")
    abstract suspend fun syncItemsOfNoChat(ownDeviceId: String): List<SyncOutboxEntity>

    @Query("DELETE FROM sync_outbox WHERE own_device_id = :ownDeviceId AND json_extract(item, '$.conv') = :conversationId")
    abstract suspend fun removeSyncItemsIn(ownDeviceId: String, conversationId: String): Int

    /** Of each chat that has one, the first row of ours that keeps the mailboxes it goes on once its chat is gone. */
    @Query(
        "SELECT * FROM sync_outbox WHERE id IN (SELECT MIN(id) FROM sync_outbox WHERE own_device_id = :ownDeviceId " +
            "AND json_extract(item, '$.t') = 'sent' AND json_extract(item, '$.via') IS NOT NULL GROUP BY json_extract(item, '$.conv'))",
    )
    abstract suspend fun keptRouteRows(ownDeviceId: String): List<SyncOutboxEntity>

    /** The oldest queued item of type [type] for [conversationId], empty for an item of no chat. */
    @Query(
        "SELECT * FROM sync_outbox WHERE own_device_id = :ownDeviceId AND json_extract(item, '$.t') = :type " +
            "AND IFNULL(json_extract(item, '$.conv'), '') = :conversationId ORDER BY id LIMIT 1",
    )
    abstract suspend fun waitingSyncItem(ownDeviceId: String, type: String, conversationId: String): SyncOutboxEntity?

    /** Whether the message ([senderDid], [wireId]) of [conversationId] is gone here: deleted, expired, or looked at once. */
    @Query(
        "SELECT EXISTS (SELECT 1 FROM message_tombstones WHERE sender_did = :senderDid AND message_id = :wireId " +
            "AND conversation_id = :conversationId AND (purge_at IS NULL OR purge_at > :now)) " +
            "OR EXISTS (SELECT 1 FROM messages WHERE wire_sender_id = :senderDid AND wire_id = :wireId " +
            "AND conversation_id = :conversationId AND (deleted_at IS NOT NULL OR (view_once = 1 AND viewed_at IS NOT NULL)))",
    )
    abstract suspend fun isGoneMessage(conversationId: String, senderDid: String, wireId: String, now: Long): Boolean

    @Query("SELECT * FROM own_devices WHERE link_peer_did = :linkPeerDid")
    abstract suspend fun ownDeviceByPeerLink(linkPeerDid: String): OwnDeviceEntity?

    @Query("SELECT COUNT(*) FROM sync_outbox WHERE own_device_id = :ownDeviceId AND item = :item")
    abstract suspend fun countSyncItem(ownDeviceId: String, item: String): Int

    @Query("SELECT rev FROM sync_revs WHERE scope = :scope")
    abstract suspend fun revOf(scope: String): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putRev(rev: SyncRevEntity)

    @Query("DELETE FROM sync_revs WHERE scope = :scope")
    abstract suspend fun dropRev(scope: String)

    @Query("SELECT tag FROM device_lists WHERE root_did = :rootDid AND own = 1")
    abstract suspend fun ownListTag(rootDid: String): String?

    @Query("SELECT * FROM devices WHERE this_device = 1")
    abstract suspend fun thisDevices(): List<DeviceEntity>

    @Query("SELECT root_did FROM devices WHERE device_did = :deviceDid AND this_device = 1")
    abstract suspend fun thisDeviceRootOf(deviceDid: String): String?

    @Query("SELECT * FROM devices WHERE owner_device_id = :ownDeviceId AND retired_at IS NULL")
    abstract suspend fun devicesOfOwn(ownDeviceId: String): List<DeviceEntity>

    /** Whether the linked device [ownDeviceId] is in the list we signed for our DID in the group [groupId]. */
    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM devices INNER JOIN group_members ON group_members.group_did = devices.root_did
            WHERE devices.owner_device_id = :ownDeviceId AND devices.retired_at IS NULL
                AND group_members.group_id = :groupId AND group_members.is_self = 1
        )
        """,
    )
    abstract suspend fun isListedInGroup(ownDeviceId: String, groupId: String): Boolean

    @Query("DELETE FROM devices WHERE owner_device_id = :ownDeviceId")
    abstract suspend fun deleteDevicesOfOwn(ownDeviceId: String): Int

    @Query("SELECT * FROM own_devices WHERE id = :id")
    abstract suspend fun ownDeviceById(id: String): OwnDeviceEntity?

    /** The device that showed a link code of ours and has not been answered by the main device yet: its pair has our link DID and no peer link DID. */
    @Query("SELECT * FROM own_devices WHERE link_our_did = :linkOurDid AND link_peer_did = ''")
    abstract suspend fun pendingJoinOn(linkOurDid: String): OwnDeviceEntity?

    @Query("DELETE FROM own_devices WHERE id = :id")
    abstract suspend fun deleteOwnDevice(id: String): Int

    @Query("DELETE FROM own_devices")
    abstract suspend fun deleteAllOwnDevices(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putPendingUnlink(unlink: PendingUnlinkEntity)

    @Query("SELECT * FROM pending_unlinks ORDER BY own_device_id")
    abstract suspend fun pendingUnlinks(): List<PendingUnlinkEntity>

    @Query("DELETE FROM pending_unlinks WHERE own_device_id = :ownDeviceId")
    abstract suspend fun deletePendingUnlink(ownDeviceId: String): Int

    @Query("DELETE FROM sync_outbox WHERE own_device_id = :ownDeviceId")
    abstract suspend fun clearSyncOutboxOf(ownDeviceId: String): Int
}
