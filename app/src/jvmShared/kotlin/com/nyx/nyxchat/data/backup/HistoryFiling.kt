package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.data.local.database.entity.MessageRecipientStatus
import com.nyx.nyxchat.data.repository.MessageControlOps
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.sync.SyncWire

/**
 * Files the history of the main device into a device that may have been in use since it was linked, or that holds this history
 * already. A row is taken only when it adds something the person has not seen or removed here:
 *  - a received message keeps the row id of the device that stored it, and every device gives it its own. An archive row whose id is
 *    held here can therefore only have come with an earlier history, and then nothing at all is taken: what is missing now was
 *    deleted since;
 *  - a message that is held under its sender and wire id, or was deleted here, stays as it is here;
 *  - a send of the main device that failed, and a copy it still owes somebody, stay the main device's to repeat;
 *  - a line about the chat that both devices wrote for one event is kept once.
 *
 * It runs inside the caller's transaction and leaves the conversations alone, but for an unread count above what is held in the end:
 * the count came with the link, and the history leaves out a disappearing message and one that was deleted since.
 */
internal class HistoryFiling private constructor(
    private val db: RawSql,
    private val ownLines: List<Line>,
    private val deletedHere: Set<String>,
    private val tombstones: Set<Pair<String, String>>,
) {
    /** A line about the chat this device wrote itself. */
    private class Line(val id: String, val chat: String, val content: String, val at: Long)

    private val takenMessages = HashSet<String>()
    private val leftMessages = HashSet<String>()
    private val takenItems = HashSet<String>()
    private val leftItems = HashSet<String>()

    /** For each chat of the archive this device has, the wire ids it held before the first of these rows. */
    private val heldBefore = HashMap<String, Set<String>>()
    private var filedEarlier = false

    /** The rows of [decoded] to insert. */
    suspend fun take(decoded: RowCodec.Decoded): List<Map<String, Any?>> = when (decoded.table) {
        "messages" -> takeMessages(decoded.rows)
        "message_recipients" -> decoded.rows.filter { it["message_id"] !in leftMessages && it["status"] !in OWED_COPIES }
        "attachments" -> decoded.rows.filter { row ->
            val taken = row["message_id"] !in leftMessages
            (if (taken) takenItems else leftItems) += row.id()
            taken
        }
        "attachment_previews" -> decoded.rows.filter { it["attachment_id"] !in leftItems }
        else -> decoded.rows.filter { it["message_id"] !in leftMessages }
    }

    /** Settles what was taken once the archive has ended, [files] being the attachment files it brought. */
    suspend fun settle(files: Set<String>) {
        dropLinesHeldTwice()
        readWhatWasRead()
        countWhatIsHeld()
        settleItems(files)
    }

    private suspend fun takeMessages(rows: List<Map<String, Any?>>): List<Map<String, Any?>> {
        val taken = ArrayList<Map<String, Any?>>()
        for (row in rows) {
            val held = if (filedEarlier) null else heldAs(row)
            if (held == Held.UNDER_ITS_ROW_ID && !isLine(row)) giveBack(taken)
            if (filedEarlier || held != null || !adds(row)) {
                leftMessages += row.id()
                continue
            }
            takenMessages += row.id()
            // The main device answers for what it sent: a peer that asks for lost messages again must not get them from here too
            taken += if (isOwn(row)) row + ("from_sync" to 1L) else row
        }
        return taken
    }

    /** This history was filed before: takes out the rows of this run, those of the batch at hand ([batch]) not inserted yet. */
    private suspend fun giveBack(batch: MutableList<Map<String, Any?>>) {
        filedEarlier = true
        batch.clear()
        for (id in takenMessages) db.execute("DELETE FROM messages WHERE id = ?", listOf(id))
        leftMessages += takenMessages
        takenMessages.clear()
    }

    private enum class Held { UNDER_ITS_ROW_ID, UNDER_ITS_WIRE_ID }

    private suspend fun heldAs(row: Map<String, Any?>): Held? = db.query(
        "SELECT MAX(id = ?1) FROM messages WHERE id = ?1 OR (wire_sender_id = ?2 AND wire_id = ?3)",
        listOf(row["id"], row["wire_sender_id"], row["wire_id"]),
    ) { c ->
        when {
            !c.next() || c.isNull(0) -> null
            c.long(0) == 1L -> Held.UNDER_ITS_ROW_ID
            else -> Held.UNDER_ITS_WIRE_ID
        }
    }

    private suspend fun adds(row: Map<String, Any?>): Boolean {
        val chat = row["conversation_id"] as? String ?: return false
        if (chat !in heldBefore) {
            if (!exists("SELECT 1 FROM conversations WHERE id = ?", chat)) return false
            heldBefore[chat] = wireIdsOf(chat)
        }
        if (isLine(row)) return true
        if (isOwn(row) && row["status"] == MessageStatus.FAILED.name) return false
        if (row["wire_id"] in deletedHere || (row["wire_sender_id"] to row["wire_id"]) in tombstones) return false
        return !heldUnderAnotherSender(chat, row)
    }

    /** A sender that moved to a new DID is renamed on each device in its own time, so the same message can be held under the other one. */
    private suspend fun heldUnderAnotherSender(chat: String, row: Map<String, Any?>): Boolean = row["wire_id"] in heldBefore.getValue(chat) &&
        exists("SELECT 1 FROM messages WHERE conversation_id = ? AND wire_id = ? AND content = ? AND type = ?", chat, row["wire_id"], row["content"], row["type"])

    private suspend fun wireIdsOf(chat: String): Set<String> = db.query("SELECT wire_id FROM messages WHERE conversation_id = ?", listOf(chat)) { c ->
        HashSet<String>().apply { while (c.next()) add(c.text(0)) }
    }

    /** Each line this device wrote stands for the nearest one of the archive that says the same, if that is near enough to be of the same event. */
    private suspend fun dropLinesHeldTwice() {
        for (line in ownLines) {
            if (line.chat !in heldBefore) continue
            val twin = db.query(
                "SELECT id FROM messages WHERE conversation_id = ? AND type = 'SYSTEM' AND content = ? AND id <> ? AND ABS(timestamp - ?) <= ? ORDER BY ABS(timestamp - ?)",
                listOf(line.chat, line.content, line.id, line.at, SAME_EVENT_MS, line.at),
            ) { c ->
                var found: String? = null
                while (found == null && c.next()) found = c.text(0).takeIf { it in takenMessages }
                found
            } ?: continue
            db.execute("DELETE FROM messages WHERE id = ?", listOf(twin))
            takenMessages -= twin
        }
    }

    /** A chat keeps its unread count, so of the messages it counts only the newest stay unread and what was filed beyond them is read. */
    private suspend fun readWhatWasRead() {
        for (chat in heldBefore.keys) {
            val beyond = db.query(
                "SELECT id FROM messages WHERE conversation_id = ?1 AND $UNREAD " +
                    "ORDER BY timestamp DESC, id DESC LIMIT -1 OFFSET (SELECT unread_count FROM conversations WHERE id = ?1)",
                listOf(chat),
            ) { c -> ArrayList<String>().apply { while (c.next()) add(c.text(0)) } }
            for (id in beyond) if (id in takenMessages) db.execute("UPDATE messages SET status = 'READ' WHERE id = ?", listOf(id))
        }
    }

    private suspend fun countWhatIsHeld() = db.execute(
        "UPDATE conversations SET unread_count = (SELECT COUNT(*) FROM messages WHERE conversation_id = conversations.id AND $UNREAD) " +
            "WHERE unread_count > (SELECT COUNT(*) FROM messages WHERE conversation_id = conversations.id AND $UNREAD)",
    )

    /** An item whose file did not come is fetched again, or ends as expired when it has no blob to fetch. */
    private suspend fun settleItems(files: Set<String>) {
        for (id in takenItems) {
            val settled = db.query("SELECT transfer_state, local_file, blob_id FROM attachments WHERE id = ?", listOf(id)) { c ->
                when {
                    !c.next() || c.text(0) != "AVAILABLE" -> null
                    !c.isNull(1) && c.text(1) in files -> null
                    c.isNull(2) -> "EXPIRED"
                    else -> "REMOTE"
                }
            }
            if (settled != null) db.execute("UPDATE attachments SET transfer_state = ?, transferred_bytes = 0, local_file = NULL WHERE id = ?", listOf(settled, id))
        }
    }

    private suspend fun exists(sql: String, vararg args: Any?): Boolean = db.query(sql, args.toList()) { it.next() }

    companion object {
        /** The files under `attachments/` that the attachments held here name. */
        suspend fun filesNamed(db: RawSql): Set<String> = db.query("SELECT local_file, source_uri FROM attachments") { c ->
            HashSet<String>().apply {
                while (c.next()) for (column in 0..1) if (!c.isNull(column)) add(c.text(column))
            }
        }

        /** The mediator holds a frame for its devices for less than this, so two lines further apart are not of one event. */
        private const val SAME_EVENT_MS = MessageControlOps.TOMBSTONE_RETENTION_MS

        /** A received message that was not read. None is ever SENT: that is one of ours from another device, which an attachment did not say in from_sync before. */
        private const val UNREAD = "status NOT IN ('READ', 'SENT') AND wire_id <> id AND from_sync = 0 AND type <> 'SYSTEM'"

        private val OWED_COPIES = setOf(MessageRecipientStatus.SENDING.name, MessageRecipientStatus.FAILED.name, MessageRecipientStatus.AWAITING_SESSION.name)

        suspend fun into(db: RawSql, now: Long): HistoryFiling = HistoryFiling(db, ownLines(db), deletedHere(db), tombstones(db, now))

        private suspend fun ownLines(db: RawSql): List<Line> = db.query("SELECT id, conversation_id, content, timestamp FROM messages WHERE type = 'SYSTEM'") { c ->
            ArrayList<Line>().apply { while (c.next()) add(Line(c.text(0), c.text(1), c.text(2), c.long(3))) }
        }

        /** The wire ids of what was deleted here and the main device has not been told of: a message of ours leaves no tombstone, so the archive may still hold it. */
        private suspend fun deletedHere(db: RawSql): Set<String> = db.query("SELECT item FROM sync_outbox WHERE item LIKE '%${SyncItem.LOCAL_DELETE}%'") { c ->
            HashSet<String>().apply { while (c.next()) (SyncWire.parseItem(c.text(0)) as? SyncItem.LocalDelete)?.let { addAll(it.ids) } }
        }

        private suspend fun tombstones(db: RawSql, now: Long): Set<Pair<String, String>> = db.query(
            "SELECT sender_did, message_id FROM message_tombstones WHERE purge_at IS NULL OR purge_at > ?",
            listOf(now),
        ) { c -> HashSet<Pair<String, String>>().apply { while (c.next()) add(c.text(0) to c.text(1)) } }

        private fun Map<String, Any?>.id(): String = this["id"] as? String ?: throw ArchiveCorruptException("A row has no id")

        private fun isLine(row: Map<String, Any?>) = row["type"] == MessageType.SYSTEM.name

        /** A message the main device wrote itself travels under its row id; every other one has a row id of its own. */
        private fun isOwn(row: Map<String, Any?>) = !isLine(row) && row["id"] == row["wire_id"]
    }
}
