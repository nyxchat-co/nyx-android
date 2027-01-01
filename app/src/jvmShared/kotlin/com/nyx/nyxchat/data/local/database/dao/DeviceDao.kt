package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.nyx.nyxchat.data.local.database.KIND_COPY
import com.nyx.nyxchat.data.local.database.KIND_RELAYED_DELETE
import com.nyx.nyxchat.data.local.database.SYNC_COPY
import com.nyx.nyxchat.data.local.database.SYNC_PASSING
import com.nyx.nyxchat.data.local.database.SYNC_RELAYED_DELETE
import com.nyx.nyxchat.data.local.database.entity.DeviceClosingEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceListEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.PendingUnlinkEntity
import com.nyx.nyxchat.data.local.database.entity.SpareInEntity
import com.nyx.nyxchat.data.local.database.entity.SpareOutEntity
import com.nyx.nyxchat.data.local.database.entity.SyncOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.SyncRevEntity
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.DidCommTypes
import kotlinx.coroutines.flow.Flow

/** A chat that has items queued for a device, and the id of the oldest of them. */
data class WaitingChat(val conv: String, val oldest: Long)

/** What one queued item counts for under the caps; [sender] is who wrote a relayed delete. */
data class QueuedSize(val id: Long, val sender: String?, val bytes: Long)

/** One chat of [DeviceDao.observeChatSetups]; [did] is null when this device has none there. */
class ChatSetupRow(val conversationId: String, val did: String?, val list: ByteArray?, val wait: Long?, val isNew: Boolean, val askedAt: Long? = null) {
    override fun toString() = "ChatSetupRow"
}

/** DAO of the multi-device tables: device lists, devices, spare bundles, own devices and the sync outbox. */
/**
 * The scope prefix in `sync_revs` under which the main device keeps where a root of ours moved: `moved-root:<old DID> <new DID>`, never
 * exported or sent. A linked device that had no DID under the old root reports one for it still.
 */
const val MOVED_ROOT_SCOPE = "moved-root:"
const val MOVED_ROOT_SCOPE_END = "moved-root;"

/** The scope prefix in `sync_revs` that marks a chat a linked device learned of after the link: `new-chat:<conversation id>`. */
const val NEW_CHAT_SCOPE = "new-chat:"

/**
 * The scope prefix in `sync_revs` that marks a linked device of a peer the mediator answered as closed: `closed-device:<did>`.
 * It is not `retired_at`, which would refuse the next list that names the device.
 */
const val CLOSED_DEVICE_SCOPE = "closed-device:"

/** The scope prefix in `sync_revs` that marks a linked device of ours which said in its `link-accept` that it gives closings: `gives-closings:<own device id>`. */
const val GIVES_CLOSINGS_SCOPE = "gives-closings:"

/** The scope of the wait of a mailbox a linked device has just made, before its DID (`NewMailboxWait`), and the first scope after them. */
const val NEW_MAILBOX_SCOPE = "mailbox-wait:"
const val NEW_MAILBOX_SCOPE_END = "mailbox-wait;"

/** The scope prefix in `sync_revs` under which a linked device notes that the person asked for a chat, before its DID: when, in ms. */
const val ASKED_SCOPE = "setup-asked:"

/** The scope prefix in `sync_revs` that marks a chat whose first opening was explained: `setup-seen:<conversation id>`. */
const val EXPLAINED_SCOPE = "setup-seen:"

/** The scope prefix in `sync_revs` that marks a chat whose offer was closed: `setup-offered:<conversation id>`. */
const val OFFERED_SCOPE = "setup-offered:"

/**
 * What the main device keeps of a report of a linked device until the chat of its root is on a mailbox: `held-keys:<root>\n<own device
 * id>\n<the item>`, and the first scope after them.
 */
const val HELD_KEYS_SCOPE = "held-keys:"
const val HELD_KEYS_SCOPE_END = "held-keys;"

/** The scope in `sync_revs` that says a linked device heard its main one keeps such reports ([HELD_KEYS_SCOPE]). */
const val MAIN_HOLDS_SCOPE = "main-holds-unmoved"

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
     * [enqueueSync] of an item of the chat [conversationId] that, in the same write, drops what is past [maxItems] and then
     * past [maxBytes]. Over the first, the sender with the most of our copies of the chat loses its oldest; over the second,
     * the sender with the most bytes of them does. A sender's rosters go after its other copies, and what we sent is one
     * sender. The relayed deletes are capped for each sender alone, one that took something away going last. What this
     * account asks for itself is neither counted nor dropped.
     */
    @Transaction
    open suspend fun enqueueSyncCapped(row: SyncOutboxEntity, conversationId: String, maxItems: Int, maxBytes: Long) {
        val id = enqueueSync(row)
        val capped = when (cappedKind(id)) {
            KIND_COPY -> listOf(copySizes(row.ownDeviceId, conversationId))
            KIND_RELAYED_DELETE -> relayedDeleteSizes(row.ownDeviceId, conversationId).groupBy { it.sender }.values
            else -> emptyList()
        }
        for (stayingFirst in capped) {
            val kept = within(within(stayingFirst, maxItems.toLong()) { 1L }, maxBytes) { it.bytes }.mapTo(HashSet()) { it.id }
            stayingFirst.filterNot { it.id in kept }.forEach { removeSyncItem(it.id) }
        }
    }

    /**
     * What of [stayingFirst] stays within [limit] of what [measure] counts, when the sender that has the most of it gives up
     * its last one until the rest fits. Of senders that are level, the oldest goes first.
     */
    private fun within(stayingFirst: List<QueuedSize>, limit: Long, measure: (QueuedSize) -> Long): List<QueuedSize> {
        if (stayingFirst.sumOf(measure) <= limit) return stayingFirst
        // What its sender holds up to and with each one: the largest of these is always the next to go
        val held = HashMap<String?, Long>()
        val upTo = stayingFirst.map { size ->
            val sum = (held[size.sender] ?: 0L) + measure(size)
            held[size.sender] = sum
            sum to size
        }.sortedWith(compareBy<Pair<Long, QueuedSize>> { it.first }.thenByDescending { it.second.id })
        var total = 0L
        return upTo.map { it.second }.takeWhile {
            total += measure(it)
            total <= limit
        }
    }

    /**
     * [enqueueSync], capped as [enqueueSyncCapped] when [cappedChat] names a chat, unless [gone] answers true. It is asked
     * inside the write: a delete that landed between the two would leave the copy it meant to take.
     */
    @Transaction
    open suspend fun enqueueSyncUnless(row: SyncOutboxEntity, cappedChat: String?, maxItems: Int, maxBytes: Long, gone: suspend () -> Boolean): Boolean {
        if (gone()) return false
        if (cappedChat != null) enqueueSyncCapped(row, cappedChat, maxItems, maxBytes) else enqueueSync(row)
        return true
    }

    @Query("SELECT CASE WHEN $SYNC_COPY THEN $KIND_COPY WHEN $SYNC_RELAYED_DELETE THEN $KIND_RELAYED_DELETE ELSE 0 END FROM sync_outbox WHERE id = :id")
    abstract suspend fun cappedKind(id: Long): Int

    /** Newest first, rosters ahead of the rest. */
    @Query(
        "SELECT id, json_extract(item, '$.from') AS sender, LENGTH(CAST(item AS BLOB)) AS bytes FROM sync_outbox " +
            "WHERE own_device_id = :ownDeviceId AND $SYNC_COPY AND json_extract(item, '$.conv') = :conversationId " +
            "ORDER BY IFNULL(json_extract(item, '$.inner.type'), '') = '${DidCommTypes.GROUP_MEMBERS}' DESC, id DESC",
    )
    abstract suspend fun copySizes(ownDeviceId: String, conversationId: String): List<QueuedSize>

    @Query(
        "SELECT id, json_extract(item, '$.from') AS sender, LENGTH(CAST(item AS BLOB)) AS bytes FROM sync_outbox " +
            "WHERE own_device_id = :ownDeviceId AND $SYNC_RELAYED_DELETE AND json_extract(item, '$.conv') = :conversationId " +
            "ORDER BY json_extract(item, '$.held') IS NULL, id DESC",
    )
    abstract suspend fun relayedDeleteSizes(ownDeviceId: String, conversationId: String): List<QueuedSize>

    /** A copy, or a relayed delete, that has waited since before [before] is not kept any longer ([SYNC_PASSING]). */
    @Query("DELETE FROM sync_outbox WHERE queued_at < :before AND $SYNC_PASSING")
    abstract suspend fun removeSyncCopiesBefore(before: Long): Int

    /** Nothing passed on from a linked device is kept once it has waited since before [before], a delete included. */
    @Query("DELETE FROM sync_outbox WHERE queued_at < :before AND json_extract(item, '$.relayed') IS NOT NULL")
    abstract suspend fun removeRelayedBefore(before: Long): Int

    /**
     * Drops a passed on message whose disappearing timer ran out while it waited. No message here runs that timer, so it is
     * read from the message itself and counted from when it was queued, not from the sender's clock: one behind ours would
     * drop it at once, one ahead would keep it past its time.
     */
    @Query(
        "DELETE FROM sync_outbox WHERE json_extract(item, '$.relayed') IS NOT NULL AND json_extract(item, '$.t') = 'sent' AND " +
            "queued_at + 1000 * (CASE WHEN json_valid(json_extract(item, '$.inner.body')) AND " +
            "json_extract(json_extract(item, '$.inner.body'), '$.timer.secs') > 0 " +
            "THEN MAX(json_extract(json_extract(item, '$.inner.body'), '$.timer.secs'), :minSecs) END) <= :now",
    )
    abstract suspend fun removeRunOutRelayed(now: Long, minSecs: Int): Int

    /** Leaves the newest [keep] of the rows passed on from linked devices that wait for [ownDeviceId]. */
    @Query(
        "DELETE FROM sync_outbox WHERE id IN (SELECT id FROM sync_outbox WHERE own_device_id = :ownDeviceId " +
            "AND json_extract(item, '$.relayed') IS NOT NULL ORDER BY id DESC LIMIT -1 OFFSET :keep)",
    )
    abstract suspend fun trimRelayed(ownDeviceId: String, keep: Int): Int

    /** The state of a chat that is gone here is given up as a copy is, after the same wait. */
    @Query(
        "DELETE FROM sync_outbox WHERE queued_at < :before AND json_extract(item, '$.t') IN ('conv', 'read', 'local-delete', 'picture') " +
            "AND json_extract(item, '$.conv') <> '${Conversation.NOTE_TO_SELF_SYNC_ID}' AND json_extract(item, '$.conv') NOT IN (SELECT id FROM conversations)",
    )
    abstract suspend fun removeSyncStateOfGoneChatsBefore(before: Long): Int

    /**
     * The note of a moved root ([MOVED_ROOT_SCOPE]) goes when the chat it leads to is gone: the one whose new DID no chat names and no
     * later note starts from. So a chain goes from its end, one note at each call.
     */
    @Query(
        "DELETE FROM sync_revs WHERE scope >= '$MOVED_ROOT_SCOPE' AND scope < 'moved-root;' " +
            "AND NOT EXISTS (SELECT 1 FROM conversations WHERE instr(participants, substr(sync_revs.scope, instr(sync_revs.scope, ' ') + 1)) > 0) " +
            "AND NOT EXISTS (SELECT 1 FROM group_members WHERE is_self = 1 AND group_did = substr(sync_revs.scope, instr(sync_revs.scope, ' ') + 1)) " +
            "AND NOT EXISTS (SELECT 1 FROM sync_revs AS later WHERE later.scope >= '$MOVED_ROOT_SCOPE' || substr(sync_revs.scope, instr(sync_revs.scope, ' ') + 1) || ' ' " +
            "AND later.scope < '$MOVED_ROOT_SCOPE' || substr(sync_revs.scope, instr(sync_revs.scope, ' ') + 1) || '!')",
    )
    abstract suspend fun removeMovedRootsOfGoneChats()

    /** The marks of a chat that is gone, as new, explained and offered, go with it. */
    @Query(
        "DELETE FROM sync_revs WHERE (scope >= '$NEW_CHAT_SCOPE' AND scope < 'new-chat;' AND substr(scope, length('$NEW_CHAT_SCOPE') + 1) NOT IN (SELECT id FROM conversations)) " +
            "OR (scope >= '$EXPLAINED_SCOPE' AND scope < 'setup-seen;' AND substr(scope, length('$EXPLAINED_SCOPE') + 1) NOT IN (SELECT id FROM conversations)) " +
            "OR (scope >= '$OFFERED_SCOPE' AND scope < 'setup-offered;' AND substr(scope, length('$OFFERED_SCOPE') + 1) NOT IN (SELECT id FROM conversations))",
    )
    abstract suspend fun removeMarksOfGoneChats()

    /** The times kept for a group's ring key ([GroupRingKeyDao]) go with its chat. */
    @Query(
        "DELETE FROM sync_revs WHERE (scope >= 'ring-key:' AND scope < 'ring-key;' AND substr(scope, length('ring-key:') + 1) NOT IN (SELECT id FROM conversations)) " +
            "OR (scope >= 'ring-key-wait:' AND scope < 'ring-key-wait;' AND substr(scope, length('ring-key-wait:') + 1) NOT IN (SELECT id FROM conversations))",
    )
    abstract suspend fun removeRingKeyTimesOfGoneChats()

    /** Drops the queued `contact` items that tell of the chat [conversationId], each of which tells of one. */
    @Query("DELETE FROM sync_outbox WHERE json_extract(item, '$.t') = 'contact' AND json_extract(item, '$.rows[0].conv') = :conversationId")
    abstract suspend fun removeContactItemOf(conversationId: String): Int

    @Query("SELECT EXISTS (SELECT 1 FROM conversations WHERE id = :conversationId)")
    abstract suspend fun hasConversation(conversationId: String): Boolean

    /** Queues what [ownDeviceId] is owed in the chats again, in its order, behind all the rest it is owed. */
    @Transaction
    open suspend fun moveChatItemsBehind(ownDeviceId: String) {
        val last = lastSyncItemOf(ownDeviceId) ?: return
        copyChatItemsOf(ownDeviceId)
        removeChatItemsUpTo(ownDeviceId, last)
    }

    @Query("SELECT MAX(id) FROM sync_outbox WHERE own_device_id = :ownDeviceId")
    protected abstract suspend fun lastSyncItemOf(ownDeviceId: String): Long?

    @Query(
        "INSERT INTO sync_outbox (own_device_id, item, queued_at) SELECT own_device_id, item, queued_at FROM sync_outbox " +
            "WHERE own_device_id = :ownDeviceId AND json_extract(item, '$.conv') IS NOT NULL ORDER BY id",
    )
    protected abstract suspend fun copyChatItemsOf(ownDeviceId: String)

    @Query("DELETE FROM sync_outbox WHERE own_device_id = :ownDeviceId AND id <= :last AND json_extract(item, '$.conv') IS NOT NULL")
    protected abstract suspend fun removeChatItemsUpTo(ownDeviceId: String, last: Long)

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

    /** The queued items that say we left a group, of every device. */
    @Query(
        "SELECT * FROM sync_outbox WHERE json_extract(item, '$.t') = 'sent' AND json_extract(item, '$.inner.type') = '${DidCommTypes.GROUP_LEAVE}' " +
            "ORDER BY own_device_id, id",
    )
    abstract suspend fun queuedSyncLeaves(): List<SyncOutboxEntity>

    /** Drops the words of a ring that wait for any device ([com.nyx.nyxchat.domain.call.CallHandledSync]). */
    @Query("DELETE FROM sync_outbox WHERE json_extract(item, '$.t') = 'sent' AND json_extract(item, '$.inner.type') = '${DidCommTypes.GCALL_HANDLED}'")
    abstract suspend fun removeCallWords(): Int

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

    @Query("UPDATE sync_outbox SET item = :item WHERE id = :id")
    abstract suspend fun rewriteSyncItem(id: Long, item: String): Int

    @Query("SELECT * FROM own_devices WHERE link_peer_did = :linkPeerDid")
    abstract suspend fun ownDeviceByPeerLink(linkPeerDid: String): OwnDeviceEntity?

    @Query("SELECT COUNT(*) FROM sync_outbox WHERE own_device_id = :ownDeviceId AND item = :item")
    abstract suspend fun countSyncItem(ownDeviceId: String, item: String): Int

    /** The first scope of `sync_revs` from [from] up to [before]: what is noted under a prefix ([MOVED_ROOT_SCOPE]). */
    @Query("SELECT scope FROM sync_revs WHERE scope >= :from AND scope < :before LIMIT 1")
    abstract suspend fun scopeBetween(from: String, before: String): String?

    @Query("DELETE FROM sync_revs WHERE scope >= :from AND scope < :before")
    abstract suspend fun dropScopesBetween(from: String, before: String)

    @Query("SELECT rev FROM sync_revs WHERE scope = :scope")
    abstract suspend fun revOf(scope: String): Long?

    /** What is noted under a prefix, from [from] up to [before]. */
    @Query("SELECT * FROM sync_revs WHERE scope >= :from AND scope < :before")
    abstract suspend fun revsBetween(from: String, before: String): List<SyncRevEntity>

    /** Drops the reports kept for [ownDeviceId] ([HELD_KEYS_SCOPE]). */
    @Query("DELETE FROM sync_revs WHERE scope >= '$HELD_KEYS_SCOPE' AND scope < '$HELD_KEYS_SCOPE_END' AND instr(scope, char(10) || :ownDeviceId || char(10)) > 0")
    abstract suspend fun dropHeldKeysOf(ownDeviceId: String)

    /** The scopes under a prefix, from [from] up to [before], noted as [rev]. */
    @Query("SELECT scope FROM sync_revs WHERE scope >= :from AND scope < :before AND rev = :rev")
    abstract fun observeScopesAt(from: String, before: String, rev: Long): Flow<List<String>>

    /** The mailboxes made for a chat that no device row names. */
    @Query("SELECT did FROM mailboxes WHERE conversation IS NOT NULL AND state != 'CLOSING' AND replaces IS NULL AND moves_to IS NULL AND did NOT IN (SELECT device_did FROM devices)")
    abstract suspend fun unnamedChatMailboxes(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putRev(rev: SyncRevEntity)

    @Query("DELETE FROM sync_revs WHERE scope = :scope")
    abstract suspend fun dropRev(scope: String)

    @Query("SELECT tag FROM device_lists WHERE root_did = :rootDid AND own = 1")
    abstract suspend fun ownListTag(rootDid: String): String?

    @Query("SELECT * FROM devices WHERE this_device = 1")
    abstract suspend fun thisDevices(): List<DeviceEntity>

    /** Whether another device of the account is the main one: this device is then a linked one. */
    @Query("SELECT COUNT(*) > 0 FROM own_devices WHERE main = 1")
    abstract fun observeIsLinked(): kotlinx.coroutines.flow.Flow<Boolean>

    /** The chats this device learned of after the link ([NEW_CHAT_SCOPE]). */
    @Query("SELECT id FROM conversations WHERE '$NEW_CHAT_SCOPE' || id IN (SELECT scope FROM sync_revs)")
    abstract suspend fun newChats(): List<String>

    /**
     * Every active direct chat with a peer and every group we are in, with what says whether it works on this linked device: our DID
     * there, the list the main device signed for that root, the wait of a new mailbox, the mark of a new chat and when it was asked for. It emits anew at every
     * change of any of them. Gson writes an `=` of a DID escaped in the participants.
     */
    @Query(
        "SELECT c.id AS conversationId, d.device_did AS did, l.blob AS list, w.rev AS wait, " +
            "EXISTS(SELECT 1 FROM sync_revs n WHERE n.scope = '$NEW_CHAT_SCOPE' || c.id) AS isNew, a.rev AS askedAt " +
            "FROM conversations c " +
            "LEFT JOIN devices d ON d.this_device = 1 AND (" +
            "(c.type = 'DIRECT' AND instr(replace(c.participants, '\\u003d', '='), '\"' || d.root_did || '\"') > 0) OR " +
            "(c.type = 'GROUP' AND d.root_did IN (SELECT m.group_did FROM group_members m WHERE m.group_id = c.id AND m.is_self = 1))) " +
            "LEFT JOIN device_lists l ON l.root_did = d.root_did AND l.own = 1 " +
            "LEFT JOIN sync_revs w ON w.scope = '$NEW_MAILBOX_SCOPE' || d.device_did " +
            "LEFT JOIN sync_revs a ON a.scope = '$ASKED_SCOPE' || d.device_did " +
            "WHERE (c.type = 'DIRECT' AND c.status = 'ACTIVE' AND instr(c.participants, '\"isCurrentUser\":false') > 0) OR " +
            "(c.type = 'GROUP' AND EXISTS(SELECT 1 FROM group_members m WHERE m.group_id = c.id AND m.is_self = 1))",
    )
    abstract fun observeChatSetups(): kotlinx.coroutines.flow.Flow<List<ChatSetupRow>>

    /** Deletes the waits of mailboxes this device has no more, and the asks for DIDs it has no more. */
    @Query(
        "DELETE FROM sync_revs WHERE (scope >= '$NEW_MAILBOX_SCOPE' AND scope < '$NEW_MAILBOX_SCOPE_END' AND " +
            "substr(scope, length('$NEW_MAILBOX_SCOPE') + 1) NOT IN (SELECT device_did FROM devices WHERE this_device = 1)) " +
            "OR (scope >= '$ASKED_SCOPE' AND scope < 'setup-asked;' AND substr(scope, length('$ASKED_SCOPE') + 1) NOT IN (SELECT device_did FROM devices WHERE this_device = 1))",
    )
    abstract suspend fun removeMailboxWaitsOfGoneDids()

    @Query("SELECT root_did FROM devices WHERE device_did = :deviceDid AND this_device = 1")
    abstract suspend fun thisDeviceRootOf(deviceDid: String): String?

    @Query("SELECT * FROM devices WHERE owner_device_id = :ownDeviceId AND retired_at IS NULL")
    abstract suspend fun devicesOfOwn(ownDeviceId: String): List<DeviceEntity>

    /** [devicesOfOwn] with the retired rows. */
    @Query("SELECT * FROM devices WHERE owner_device_id = :ownDeviceId")
    abstract suspend fun everyDeviceOfOwn(ownDeviceId: String): List<DeviceEntity>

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

    /** Kept as first held: a closing filed again must not lose when it is owed. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun putClosing(closing: DeviceClosingEntity)

    @Query("SELECT * FROM device_closings WHERE own_device_id = :ownDeviceId ORDER BY did")
    abstract suspend fun closingsOf(ownDeviceId: String): List<DeviceClosingEntity>

    /** The linked devices that gave a closing, or said they give them ([GIVES_CLOSINGS_SCOPE]). */
    @Query(
        "SELECT own_device_id FROM device_closings UNION " +
            "SELECT substr(scope, length('$GIVES_CLOSINGS_SCOPE') + 1) FROM sync_revs WHERE scope >= '$GIVES_CLOSINGS_SCOPE' AND scope < 'gives-closings;'",
    )
    abstract fun observeClosingOwners(): kotlinx.coroutines.flow.Flow<List<String>>

    /** Whether a closing holds at [held] on a mailbox of ours that still stands. */
    @Query("SELECT EXISTS (SELECT 1 FROM device_closings c JOIN mailboxes m ON m.did = c.via WHERE c.owed_at = :held)")
    abstract fun observeHeldClosings(held: Long): Flow<Boolean>

    /** Every closing of each device that is owed one, those that are not owed with them. */
    @Query("SELECT * FROM device_closings WHERE own_device_id IN (SELECT own_device_id FROM device_closings WHERE owed_at IS NOT NULL) ORDER BY own_device_id, did")
    abstract suspend fun closingsOfOwingDevices(): List<DeviceClosingEntity>

    @Query("UPDATE device_closings SET owed_at = :at WHERE did IN (:dids)")
    abstract suspend fun oweClosings(dids: List<String>, at: Long)

    /** The closing of a DID the device reported itself takes the place of one it gave as its account's. */
    @Transaction
    open suspend fun putReportedClosing(closing: DeviceClosingEntity) {
        dropAccountClosing(closing.did)
        putClosing(closing)
    }

    @Query("DELETE FROM device_closings WHERE did = :did AND account = 1")
    protected abstract suspend fun dropAccountClosing(did: String)

    /** The closings that went on the root [old] of ours go on [new]: the devices of the root moved with it. */
    @Query("UPDATE device_closings SET via = :new WHERE via = :old")
    abstract suspend fun moveClosings(old: String, new: String)
}
