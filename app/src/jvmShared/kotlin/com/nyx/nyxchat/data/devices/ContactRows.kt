package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.backup.BackupDatabase
import com.nyx.nyxchat.data.backup.RawSql
import com.nyx.nyxchat.data.backup.RowCodec
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.NEW_CHAT_SCOPE
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.sync.ContactSource
import com.nyx.nyxchat.domain.devices.ContactRow
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupInviteStatus
import com.nyx.nyxchat.domain.model.GroupMemberLeftReason
import com.nyx.nyxchat.utils.isStoreFailure
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The `contact` item of protocol 7.7: a chat made after linking, as the rows of the tables it lives in. [rows] reads them on the
 * device that made the chat, [file] writes them on the other. A chat that is already there is left as it is, so an item that comes twice
 * or after the snapshot changes nothing; only a group we left and joined again is taken over ([rejoin]), and a chat that waited for the other person goes active ([activate]). Those two change a chat this device has, so the main device alone asks for them: it is the one that joins and pairs, for a linked device too. No secret of the chat travels: the pairing secret, the scan intake and nonce and the draft are blanked.
 *
 * What [file] adds or takes over is marked as new on this device ([NEW_CHAT_SCOPE]), in the transaction that writes it: the chats the link
 * brought carry no mark.
 */
@Singleton
class ContactRows @Inject constructor(
    private val database: BackupDatabase,
    private val roots: OwnRoots,
    private val conversations: ConversationDao,
) : ContactSource {

    override suspend fun chats(only: String?): List<String> = if (only == null) roots.all().map { it.conversationId } else listOfNotNull(chatOf(only)?.conversationId)

    override suspend fun waiting(only: String?): List<String> = (if (only == null) roots.allWaiting() else listOfNotNull(roots.waiting(only))).map { it.conversationId }

    override suspend fun rows(conversation: String): ContactRow? = (chatOf(conversation) ?: roots.waiting(conversation))?.let { chat -> database.transaction { read(chat) } }

    private suspend fun chatOf(conversation: String): OwnRootChat? = roots.rootOfConversation(conversation)?.let { roots.of(it) }?.takeIf { it.conversationId == conversation }

    private suspend fun RawSql.read(chat: OwnRootChat): ContactRow? {
        val conversation = records("conversations", "SELECT * FROM conversations WHERE id = ?", chat.conversationId) { row ->
            row["pair_secret"] = null
            row["scan_nonce"] = null
            row["scan_intake"] = null
            row["draft_text"] = null
            row["draft_reply_to_id"] = null
            row["draft_at"] = null
            row["unread_count"] = 0L
        } ?: return null
        val type = conversation.second.firstOrNull()?.get("type") as? String ?: return null
        val kind = if (type == ConversationType.GROUP.name) LinkItems.KIND_GROUP else LinkItems.KIND_DIRECT
        val name = conversation.second.firstOrNull()?.get("display_name") as? String ?: ""
        val data = mutableListOf(conversation.first)
        if (kind == LinkItems.KIND_DIRECT) {
            records("contacts", "SELECT * FROM contacts WHERE did IN (${chat.peers.joinToString { "?" }})", *chat.peers.toTypedArray())?.let { data += it.first }
        } else {
            records("group_members", "SELECT * FROM group_members WHERE group_id = ?", chat.conversationId)?.let { data += it.first }
        }
        records("conversation_avatars", "SELECT * FROM conversation_avatars WHERE conversation_id = ?", chat.conversationId)?.let { data += it.first }
        return ContactRow(chat.conversationId, kind, name, data)
    }

    private suspend fun RawSql.records(table: String, sql: String, vararg args: Any, edit: (MutableMap<String, Any?>) -> Unit = {}): Pair<String, List<Map<String, Any?>>>? {
        val rows = ArrayList<MutableMap<String, Any?>>()
        query(sql, args.toList()) { cursor ->
            while (cursor.next()) rows += RowCodec.readRow(cursor).toMutableMap().also(edit)
        }
        if (rows.isEmpty()) return null
        val array = JSONArray().apply { rows.forEach { put(RowCodec.encodeRow(it)) } }
        return RowCodec.encodeRecord(table, array).toString(Charsets.UTF_8) to rows
    }

    override suspend fun file(items: List<ContactRow>, fromMain: Boolean): List<String> {
        val filed = ArrayList<String>()
        for (item in items) {
            val known = conversations.getConversationById(item.conv)
            val decoded = try {
                item.data.map { RowCodec.decodeRecord(it.toByteArray(Charsets.UTF_8)) }
            } catch (e: Exception) {
                Logger.d(TAG, "A contact item that is not readable dropped")
                continue
            }
            val byTable = decoded.associateBy { it.table }
            if (decoded.any { it.table !in ALLOWED } || byTable.size != decoded.size || !fits(item, byTable[CONVERSATIONS])) {
                Logger.d(TAG, "A contact item with rows it may not carry dropped")
                continue
            }
            if (decoded.any { !belongs(item, it) }) {
                Logger.d(TAG, "A contact item with rows of another chat dropped")
                continue
            }
            try {
                if (known != null) {
                    if (fromMain && (rejoin(known, byTable) || activate(known, byTable))) filed += item.conv
                    continue
                }
                database.transaction {
                    for (table in ALLOWED) byTable[table]?.rows?.forEach { insert(table, it) }
                    markNew(item.conv)
                    settleInvites(item.conv, byTable)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e.isStoreFailure()) throw e
                Logger.w(TAG, "A contact item could not be filed: ${e.javaClass.simpleName}")
                continue
            }
            // A row the schema ignores, one with no value for a required column, leaves the chat unfiled
            val status = conversations.getConversationById(item.conv)?.status ?: continue
            if (status != ConversationStatus.PENDING.name) filed += item.conv
        }
        return filed
    }

    private suspend fun RawSql.markNew(conversation: String) = execute("INSERT OR REPLACE INTO sync_revs (scope, rev) VALUES (?, 1)", listOf("$NEW_CHAT_SCOPE$conversation"))

    /** A group the item says we are in was joined on the device that sent it: the invites to it that still wait here are done. */
    private suspend fun RawSql.settleInvites(conversation: String, byTable: Map<String, RowCodec.Decoded>) {
        if (byTable[MEMBERS]?.rows.orEmpty().none { it["is_self"] == 1L && it["left_at"] == null }) return
        execute(
            "UPDATE incoming_group_invites SET status = ? WHERE group_id = ? AND status IN (?, ?)",
            listOf(GroupInviteStatus.ACCEPTED.name, conversation, GroupInviteStatus.PENDING.name, GroupInviteStatus.REVIVED.name),
        )
    }

    /**
     * Takes the newer membership of the group [known] that [byTable] carries: we left the group and joined it again. Its members come in
     * and our old messages are ours under the new group DID, as where the group was joined. The leave itself may still be on its way, by
     * another mailbox, and is then of the earlier membership. An item of the membership we have, or of one before it, changes nothing: a
     * late one does not bring back a group we left.
     *
     * @return whether the chat is that of the new membership now
     */
    private suspend fun rejoin(known: ConversationEntity, byTable: Map<String, RowCodec.Decoded>): Boolean {
        val members = byTable[MEMBERS]?.rows ?: return false
        val self = members.singleOrNull { it["is_self"] == 1L && it["left_at"] == null } ?: return false
        val ours = self["group_did"] as? String ?: return false
        val joinedAt = self["added_at"] as? Long ?: return false
        val before = ConversationMapper.toDomainModel(known).participants.filter { it.isCurrentUser }
        if (known.type != ConversationType.GROUP.name || joinedAt <= (before.maxOfOrNull { it.joinedAt } ?: return false)) return false
        val participants = byTable[CONVERSATIONS]?.rows?.single()?.get("participants") as? String ?: return false
        database.transaction {
            execute("DELETE FROM group_members WHERE group_id = ? AND left_at IS NULL", listOf(known.id))
            for (row in members) {
                execute("DELETE FROM group_members WHERE group_id = ? AND group_did = ?", listOf(known.id, row["group_did"]))
                insert(MEMBERS, row)
            }
            execute("UPDATE conversations SET status = ?, participants = ? WHERE id = ?", listOf(ConversationStatus.ACTIVE.name, participants, known.id))
            markNew(known.id)
            settleInvites(known.id, byTable)
            for (old in before.map { it.userId } - ours) {
                execute(
                    "INSERT OR IGNORE INTO ended_group_memberships (our_group_did, group_id, reason, ended_at) VALUES (?, ?, ?, ?)",
                    listOf(old, known.id, GroupMemberLeftReason.LEFT.name, joinedAt),
                )
                execute("UPDATE messages SET sender_id = ? WHERE conversation_id = ? AND sender_id = ?", listOf(ours, known.id, old))
                execute(
                    "UPDATE OR IGNORE message_reactions SET reactor_did = ? WHERE reactor_did = ? AND message_id IN (SELECT id FROM messages WHERE conversation_id = ?)",
                    listOf(ours, old, known.id),
                )
            }
        }
        return true
    }

    /**
     * The other person answered: the chat [known], which waited for that here, is active as it is on the device that made it, with its
     * contact, and counts as a chat learned of after the link. What this device keeps of the chat, a pin or a mute, stays.
     *
     * @return whether the chat went active now
     */
    private suspend fun activate(known: ConversationEntity, byTable: Map<String, RowCodec.Decoded>): Boolean {
        val row = byTable[CONVERSATIONS]?.rows?.single() ?: return false
        val waited = known.type == ConversationType.DIRECT.name && known.status == ConversationStatus.PENDING.name
        if (!waited || row["type"] != known.type || row["status"] != ConversationStatus.ACTIVE.name) return false
        val taken = TAKEN_WHEN_ACTIVE.filter { it in row }
        database.transaction {
            execute("UPDATE conversations SET ${taken.joinToString { "$it = ?" }} WHERE id = ?", taken.map { row[it] } + known.id)
            for (table in ALLOWED - CONVERSATIONS) byTable[table]?.rows?.forEach { insert(table, it) }
            markNew(known.id)
        }
        return true
    }

    private fun fits(item: ContactRow, conversation: RowCodec.Decoded?): Boolean {
        val row = conversation?.rows?.singleOrNull() ?: return false
        val type = row["type"] as? String
        val wanted = if (item.kind == LinkItems.KIND_GROUP) ConversationType.GROUP.name else ConversationType.DIRECT.name
        return row["id"] == item.conv && type == wanted
    }

    private fun belongs(item: ContactRow, record: RowCodec.Decoded): Boolean = when (record.table) {
        "conversation_avatars" -> record.rows.all { it["conversation_id"] == item.conv }
        MEMBERS -> item.kind == LinkItems.KIND_GROUP && record.rows.all { it["group_id"] == item.conv }
        "contacts" -> item.kind == LinkItems.KIND_DIRECT
        else -> true
    }

    private suspend fun RawSql.insert(table: String, row: Map<String, Any?>) {
        require(row.isNotEmpty() && row.keys.all(COLUMN::matches)) { "A column name that is not one" }
        val columns = row.keys.toList()
        execute("INSERT OR IGNORE INTO $table (${columns.joinToString(",")}) VALUES (${columns.joinToString(",") { "?" }})", columns.map { row[it] })
    }

    private companion object {
        const val TAG = "DEVICE_LINK"
        const val CONVERSATIONS = "conversations"
        const val MEMBERS = "group_members"
        val COLUMN = Regex("[a-z][a-z0-9_]*")
        val ALLOWED = listOf(CONVERSATIONS, "contacts", MEMBERS, "conversation_avatars")
        val TAKEN_WHEN_ACTIVE = listOf("status", "participants", "display_name", "name_rev", "has_avatar", "avatar_rev", "verified_via", "verified_at")
    }
}
