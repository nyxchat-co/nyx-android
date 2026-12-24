package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.backup.BackupDatabase
import com.nyx.nyxchat.data.backup.RawSql
import com.nyx.nyxchat.data.backup.RowCodec
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.sync.ContactSource
import com.nyx.nyxchat.domain.devices.ContactRow
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The `contact` item of protocol 7.7: a chat made after linking, as the rows of the tables it lives in. [rows] reads them on the
 * device that made the chat, [file] writes them on the other. A row that is already there is left as it is, so an item that comes twice
 * or after the snapshot changes nothing, unless a new invite gave the chat two other DIDs ([mended]), and no secret of the chat travels: the pairing secret, the scan intake and nonce and the draft are blanked.
 */
@Singleton
class ContactRows @Inject constructor(
    private val database: BackupDatabase,
    private val roots: OwnRoots,
    private val conversations: ConversationDao,
    private val messages: dagger.Lazy<MessageRepository>,
) : ContactSource {

    override suspend fun chats(only: String?): List<String> = if (only == null) roots.all().map { it.conversationId } else listOfNotNull(chatOf(only)?.conversationId)

    override suspend fun rows(conversation: String): ContactRow? = chatOf(conversation)?.let { chat -> database.transaction { read(chat) } }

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

    override suspend fun file(items: List<ContactRow>): List<String> {
        val filed = ArrayList<String>()
        for (item in items) {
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
            val known = conversations.getConversationById(item.conv)
            if (known != null) {
                if (mended(known, byTable)) filed += item.conv
                continue
            }
            try {
                database.transaction {
                    for (table in ALLOWED) byTable[table]?.rows?.forEach { insert(table, it) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "A contact item could not be filed: ${e.javaClass.simpleName}")
                continue
            }
            // A row the schema ignores, one with no value for a required column, leaves the chat unfiled
            if (conversations.getConversationById(item.conv) != null) filed += item.conv
        }
        return filed
    }

    /**
     * A chat this device has already, named again by our main device: the item goes on with two other DIDs when a new invite
     * brought the chat back there, and it is brought back here in the same way. Any other item of a chat that is here changes nothing.
     */
    private suspend fun mended(known: ConversationEntity, item: Map<String, RowCodec.Decoded>): Boolean {
        val row = item.getValue(CONVERSATIONS).rows.single()
        val new = (row["participants"] as? String)?.let(ConversationMapper::deserializeParticipants).orEmpty()
        val old = ConversationMapper.toDomainModel(known).participants
        if (known.type != ConversationType.DIRECT.name || new.size != old.size || new.any { side -> old.any { it.userId == side.userId } }) return false
        return try {
            val fresh = conversations.getActiveDirectConversations().firstOrNull { chat ->
                ConversationMapper.toDomainModel(chat).participants.map { it.userId }.toSet() == new.map { it.userId }.toSet()
            }?.id ?: UUID.randomUUID().toString().also { id -> database.transaction { insert(CONVERSATIONS, row + ("id" to id)) } }
            messages.get().mendDirectConversation(fresh, known.id, contactRestored = false) {}
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "A chat could not be brought back: ${e.javaClass.simpleName}")
            false
        }
    }

    private fun fits(item: ContactRow, conversation: RowCodec.Decoded?): Boolean {
        val row = conversation?.rows?.singleOrNull() ?: return false
        val type = row["type"] as? String
        val wanted = if (item.kind == LinkItems.KIND_GROUP) ConversationType.GROUP.name else ConversationType.DIRECT.name
        return row["id"] == item.conv && type == wanted
    }

    private fun belongs(item: ContactRow, record: RowCodec.Decoded): Boolean = when (record.table) {
        "conversation_avatars" -> record.rows.all { it["conversation_id"] == item.conv }
        "group_members" -> item.kind == LinkItems.KIND_GROUP && record.rows.all { it["group_id"] == item.conv }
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
        val COLUMN = Regex("[a-z][a-z0-9_]*")
        val ALLOWED = listOf(CONVERSATIONS, "contacts", "group_members", "conversation_avatars")
    }
}
