package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.utils.memberNames
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/** The scope of an export could not be decided safely, so nothing may be written. */
internal class ExportScopeException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** One table of the archive: its name and the SQL condition (or Kotlin test) that decides which rows leave the device. */
internal class TableSpec(
    val name: String,
    /** A SQL condition over the table's own columns, or null to take every row. */
    val where: String?,
    /** The column holding a DID that must not be a whistle DID, or null. */
    val didColumn: String? = null,
    /** Columns that leave as null. */
    val blanked: Set<String> = emptySet(),
    /** Messages and what goes with them: a backup file may leave a damaged row of such a table out. In any other table damage fails the export. */
    val mayBeLost: Boolean = false,
    /** For a row that belongs to another table's row: what [where] says with a subquery, for an export that cannot run it. */
    val parent: ParentRow? = null,
)

/** The row of [table] that the [column] of a child row names. */
internal class ParentRow(val column: String, val table: String)

/**
 * The one place that decides what leaves the device: Nyx does not carry whistle threads.
 *
 * Whistle data is every row of a conversation that is not a plain DIRECT, GROUP or NOTE_TO_SELF one
 * (so a WHISTLE conversation, and one whose type is missing or unknown). The note to self is plain:
 * it is an ordinary conversation of ours, with no peer and no DID, and a restore brings it back as
 * the account's one note chat, what hangs off it (messages,
 * recipients, attachments, previews, link thumbs), `whistle_features`, the navia `pending_whistles`
 * category, and every navia `secret` whose id starts with a whistle DID. The navia `whistle_accounts`
 * registry is read for the DID in each value, which joins the whistle DIDs, and is never carried.
 * An entry whose value names no DID stops the export, because the DID to keep out would be unknown.
 *
 * The rules fail closed:
 *  - conversation-bound tables are an allow-list by conversation (a row is taken only when its
 *    conversation is DIRECT, GROUP or NOTE_TO_SELF); a row that cannot be tied to one is left out;
 *  - group tables are taken unless their `group_id` names a conversation that is not DIRECT or
 *    GROUP (a pending incoming invite has no conversation yet and is legitimate);
 *  - a secret whose id is not `did:...#key` is left out;
 *  - a whistle conversation whose participants cannot be parsed, or a pending whistle record that
 *    cannot be parsed, stops the export, because the DIDs to keep out would be unknown.
 */
internal class ExportScope private constructor(
    private val whistleDids: Set<String>,
    private val ownDids: Set<String>,
    private val forLink: Boolean = false,
    private val forHistory: Boolean = false,
) {

    /** The tables to carry, in foreign-key order. `whistle_features` is not among them. */
    val tables: List<TableSpec> = when {
        forLink -> LINK_TABLES
        forHistory -> HISTORY_TABLES
        else -> TABLES
    }

    /**
     * The same scope for the snapshot that links a device (protocol 7.7): the contacts, chats, groups and
     * device directory, and nothing else. No message, no attachment, no queued frame, no code and no secret at all:
     * every navia entry is left out, so no key of the account leaves the main device.
     */
    fun link(): ExportScope = ExportScope(whistleDids, ownDids, forLink = true)

    /**
     * The same scope for the history a main device hands a linked one over the LAN (protocol 7.7, "Linking, in order"):
     * the messages the snapshot left out, with their reactions, recipients, previews and attachments, and nothing else. No secret.
     */
    fun history(): ExportScope = ExportScope(whistleDids, ownDids, forHistory = true)

    /** Whether the row of [table] with these [values] may leave the device. */
    fun keepRow(table: TableSpec, values: Map<String, Any?>): Boolean {
        val column = table.didColumn ?: return true
        val did = values[column] as? String ?: return false
        return did !in whistleDids
    }

    /**
     * Whether a navia `secret` with this id may leave the device: an allow-list. Its DID must be
     * one of ours, named by a carried non-whistle row (our own participant of a DIRECT or GROUP
     * conversation, a group DID of ours, a DID of a carried pending connection, the mediator DID),
     * and not a whistle DID. A key nothing carried names, an orphaned whistle key included, stays.
     */
    fun keepSecret(id: String): Boolean {
        if (forLink || forHistory) return false
        val did = id.substringBefore('#', missingDelimiterValue = "")
        if (!did.startsWith("did:") || did.length <= "did:".length) return false
        return did in ownDids && did !in whistleDids
    }

    /**
     * Whether a navia entry of a carried [category] may leave. A `secret` is judged by its id; any
     * other entry is dropped when its text names a whistle DID.
     */
    fun keepNaviaEntry(category: String, key: String, value: ByteArray): Boolean {
        if (forLink || forHistory) return false
        if (category == NaviaCategory.SECRET) return keepSecret(key)
        if (whistleDids.isEmpty()) return true
        val text = value.toString(Charsets.UTF_8)
        return whistleDids.none { text.contains(it) || key.contains(it) }
    }

    companion object {
        /** The types of a plain conversation: the only ones whose content is carried. */
        private const val PLAIN_TYPES = "'DIRECT','GROUP','NOTE_TO_SELF'"
        private const val PLAIN_CONVERSATIONS = "SELECT id FROM conversations WHERE type IN ($PLAIN_TYPES)"
        private const val OTHER_CONVERSATIONS = "SELECT id FROM conversations WHERE type IS NULL OR type NOT IN ($PLAIN_TYPES)"

        // A message with a lifetime or a view-once one never leaves the device: an archive would keep
        // what the sender asked both ends to remove, and its children (items, files, reactions) follow.
        // Neither does a scheduled one: restored elsewhere it would be sent there as well as here
        private const val CARRIED_MESSAGE = "conversation_id IN ($PLAIN_CONVERSATIONS) AND ttl_secs IS NULL AND view_once = 0 AND status <> 'SCHEDULED'"
        private const val PLAIN_MESSAGES = "SELECT id FROM messages WHERE $CARRIED_MESSAGE"
        private const val NOT_WHISTLE_GROUP = "group_id NOT IN ($OTHER_CONVERSATIONS)"

        private val OF_MESSAGE = ParentRow("message_id", "messages")

        val TABLES: List<TableSpec> = listOf(
            TableSpec("contacts", null, didColumn = "did"),
            TableSpec("conversations", "type IN ($PLAIN_TYPES)"),
            TableSpec("mailboxes", "conversation IS NULL OR conversation IN ($PLAIN_CONVERSATIONS)", didColumn = "did"),
            TableSpec("conversation_avatars", "conversation_id IN ($PLAIN_CONVERSATIONS)", mayBeLost = true),
            TableSpec("contact_pictures", "conversation_id IN ($PLAIN_CONVERSATIONS)", mayBeLost = true),
            TableSpec("account_avatar", null),
            TableSpec("messages", CARRIED_MESSAGE, mayBeLost = true),
            TableSpec("message_reactions", "message_id IN ($PLAIN_MESSAGES)", mayBeLost = true, parent = OF_MESSAGE),
            TableSpec("message_control_outbox", "kind NOT IN ('GCALL_START', 'GCALL_END', 'GCALL_RING_KEY') AND conversation_id IN ($PLAIN_CONVERSATIONS)"),
            TableSpec("message_tombstones", "conversation_id IN ($PLAIN_CONVERSATIONS)"),
            TableSpec("link_preview_thumbs", "message_id IN ($PLAIN_MESSAGES)", mayBeLost = true, parent = OF_MESSAGE),
            TableSpec("message_recipients", "message_id IN ($PLAIN_MESSAGES)", mayBeLost = true, parent = OF_MESSAGE),
            TableSpec("attachments", "message_id IN ($PLAIN_MESSAGES)", mayBeLost = true, parent = OF_MESSAGE),
            TableSpec("attachment_previews", "attachment_id IN (SELECT id FROM attachments WHERE message_id IN ($PLAIN_MESSAGES))", mayBeLost = true, parent = ParentRow("attachment_id", "attachments")),
            TableSpec("pay_codes", null),
            TableSpec("device_lists", null),
            TableSpec("devices", null),
            TableSpec("own_devices", null),
            // One that waits for its turn stays with the device that queued it: 1.0.2 cannot read the state, and another device would send it again
            TableSpec("group_invites", "$NOT_WHISTLE_GROUP AND status != 'QUEUED'"),
            TableSpec("incoming_group_invites", NOT_WHISTLE_GROUP),
            TableSpec("group_members", NOT_WHISTLE_GROUP),
            TableSpec("group_roster_outbox", NOT_WHISTLE_GROUP),
            TableSpec("group_leave_outbox", NOT_WHISTLE_GROUP),
            TableSpec("group_remove_outbox", NOT_WHISTLE_GROUP),
            TableSpec("group_invite_answer_outbox", NOT_WHISTLE_GROUP),
            TableSpec("group_pending_removals", NOT_WHISTLE_GROUP),
            TableSpec("ended_group_memberships", NOT_WHISTLE_GROUP),
        )

        /**
         * The tables of the link snapshot, an allow-list: what a new device needs to know its account's chats and who it
         * talks to. `own_devices` is carried empty: a link pair belongs to the two devices that made it. The messages and
         * attachments, the frames this device owes, the entered codes and the mailboxes stay on the main device. So does the
         * pair secret of a chat: only the main device shows and scans codes, and an unlinked device would keep it.
         */
        private val LINK_TABLE_NAMES = setOf(
            "contacts",
            "conversations",
            "conversation_avatars",
            "contact_pictures",
            "account_avatar",
            "message_tombstones",
            "device_lists",
            "devices",
            "own_devices",
            "group_invites",
            "incoming_group_invites",
            "group_members",
            "ended_group_memberships",
        )

        val LINK_TABLES: List<TableSpec> = TABLES.filter { it.name in LINK_TABLE_NAMES }.map {
            when (it.name) {
                "own_devices" -> TableSpec(it.name, "0 = 1")
                "conversations" -> TableSpec(it.name, it.where, blanked = setOf("pair_secret"))
                else -> it
            }
        }

        // A history archive leaves out a message still being sent and an item that is mid-transfer: the other device could not finish either
        private const val HISTORY_MESSAGE = "$CARRIED_MESSAGE AND status <> 'SENDING'"
        private const val HISTORY_MESSAGES = "SELECT id FROM messages WHERE $HISTORY_MESSAGE"
        private const val HISTORY_ITEM = "message_id IN ($HISTORY_MESSAGES) AND transfer_state IN ('AVAILABLE', 'REMOTE', 'EXPIRED')"

        /** The tables of the history archive, an allow-list: what the link snapshot leaves out of a chat. */
        val HISTORY_TABLES: List<TableSpec> = listOf(
            TableSpec("messages", HISTORY_MESSAGE),
            TableSpec("message_reactions", "message_id IN ($HISTORY_MESSAGES)"),
            TableSpec("link_preview_thumbs", "message_id IN ($HISTORY_MESSAGES)"),
            TableSpec("message_recipients", "message_id IN ($HISTORY_MESSAGES)"),
            TableSpec("attachments", HISTORY_ITEM),
            TableSpec("attachment_previews", "attachment_id IN (SELECT id FROM attachments WHERE $HISTORY_ITEM)"),
        )

        /** The attachment files the history archive's items name. */
        const val HISTORY_FILES_SQL =
            "SELECT local_file FROM attachments WHERE local_file IS NOT NULL AND $HISTORY_ITEM " +
                "UNION SELECT source_uri FROM attachments WHERE source_uri IS NOT NULL AND source_uri NOT LIKE '%:%' AND $HISTORY_ITEM"

        /**
         * The tables of the database that are deliberately not carried.
         *
         * `inbox_journal` is the inbound journal, a record of the frames this install has taken in
         * and nothing else; a restored device starts with an empty one. An old control frame the
         * mediator delivers again after a restore is therefore not recognised as a duplicate, and
         * does not need to be: every handler decides from the state the archive does carry, so the
         * frame changes nothing. A message row keeps its (sender, wire id) key, so a replayed chat
         * message or descriptor is a duplicate of it. A `group-leave` finds the member's
         * tombstone (`group_members.left_at`) and a `group-remove` the removed member's, a roster
         * that changes nothing is a no-op, a `group-invite-accept` has no pending invite left, a
         * whistle close finds a CLOSED thread, and a `delivered` receipt moves a status that is
         * already terminal.
         *
         * `message_pending_ops` holds the reactions and edits that arrived before their message: frames
         * in flight, which a peer's resend or the next edit puts back, and which expire after 31 days.
         *
         * `group_pending_frames` holds the group messages that arrived before the roster naming their
         * sender: frames in flight, which age out after 7 days and which a restored device has no
         * roster to release.
         *
         * `chat_delete_outbox` holds the `chat-delete` frames of conversations deleted for everyone: a
         * frame in flight that names two DIDs of a chat that is gone, never worth carrying.
         *
         * `pending_invitations` holds the connection invitations still waiting for an answer,
         * which belong to a QR code this install offered and expire with it; the archive does not
         * carry them, and the scanner has to scan again.
         *
         * `ratchet_accounts`, `ratchet_sessions` and `ratchet_peers` hold the pairwise Olm state.
         * They never leave the device: a restored session would reuse message keys the live one
         * already spent, and a pickle is sealed under a key the archive does not carry anyway. A
         * restored device finds it has no account for its DIDs, mints new ones and sends every peer
         * an `init {restored}`; the DID secrets themselves are
         * carried by the navia `secret` category as before.
         *
         * `hidden_code` holds the salted tag of the secret code. It is device-local: the tag is made
         * under this install's data keys, which an archive does not carry, so a copy would match
         * nothing anywhere. The `is_hidden` column of `conversations` does travel, so a restored
         * hidden chat stays hidden on every surface; with no code it is revealed by none until the
         * user sets a new one (Settings, or the first Hide).
         *
         * `account` holds the display name, avatar and mediator DID. They travel in the archive's
         * settings record under the keys they always had, so the table itself is not carried.
         *
         * `group_calls` holds the secret of a call whose room lives 12 hours; a restored one would be a dead room. `group_ring_keys`
         * holds keys that ring members' phones; the members hand them again behind their next frame.
         *
         * `pay_tokens` are bearer secrets: a copy restored while this device lives on would race it
         * for each token, and the first `spent` answer would be read as a mark that was never set.
         * `pay_pending_issue` holds blinding secrets of a batch that may already have been signed,
         * `pay_funded` the DIDs this device marked this month and `pay_parked` the chats waiting for a
         * token; none is worth carrying. The entered codes (`pay_codes`) are, and the next epoch's batch is issued again.
         *
         * `device_lists`, `devices` and `own_devices` are the account's device directory: carried, so a main
         * device moved by a restore keeps its lists and its linked devices. `spares_in` and `spares_out` hold
         * bundles whose private halves sit in the ratchet accounts an archive never carries, and `sync_outbox`
         * holds items owed over link pairs that belong to this install, and `sync_revs` the revs of what those items
         * carried; none is carried. `pending_unlinks` is the removed devices still owed an `unlink` over a pair of this install, and is never carried. `device_closings` is what the linked devices of this install signed over their own DIDs, and is never carried: the device is asked again. `diag_event` is the diagnostic log, which belongs to this install and is never carried.
         */
        val EXCLUDED_TABLES: Set<String> = setOf(
            "whistle_features",
            "inbox_journal",
            "pending_invitations",
            "message_pending_ops",
            "group_pending_frames",
            "chat_delete_outbox",
            "ratchet_accounts",
            "ratchet_sessions",
            "ratchet_peers",
            "hidden_code",
            "account",
            "calls",
            "call_seen",
            "group_calls",
            "group_ring_keys",
            "pay_tokens",
            "pay_pending_issue",
            "pay_funded",
            "pay_parked",
            "spares_in",
            "spares_out",
            "sync_outbox",
            "pending_unlinks",
            "device_closings",
            "sync_revs",
            "diag_event",
        )

        /**
         * The attachment file names the plain conversations' items name: the ciphertext file of an
         * item and the local copy a re-encryption reads from (a `source_uri` without a scheme).
         */
        const val ATTACHMENT_FILES_SQL =
            "SELECT local_file FROM attachments WHERE local_file IS NOT NULL AND message_id IN ($PLAIN_MESSAGES) " +
                "UNION SELECT source_uri FROM attachments WHERE source_uri IS NOT NULL AND source_uri NOT LIKE '%:%' " +
                "AND message_id IN ($PLAIN_MESSAGES)"

        /**
         * Builds the scope from [database] and the raw `pending_whistles` entries of the navia
         * store (read to learn their DIDs, never written to the archive).
         *
         * @throws ExportScopeException when the whistle DIDs cannot be established
         */
        suspend fun load(
            sql: RawSql,
            pendingWhistleValues: List<ByteArray>,
            whistleAccountDids: List<String>,
            pendingConnectionValues: List<ByteArray> = emptyList(),
            mediatorDid: String? = null,
        ): ExportScope {
            val whistle = HashSet<String>()
            sql.query("SELECT participants FROM conversations WHERE id IN ($OTHER_CONVERSATIONS)") { cursor ->
                while (cursor.next()) {
                    whistle += participantDids(if (cursor.isNull(0)) null else cursor.text(0))
                }
            }
            for (value in pendingWhistleValues) collectDids(value, whistle)
            // The registry of whistle accounts names every whistle DID ever made, a closed whistle's too
            whistle += whistleAccountDids

            val own = HashSet<String>()
            mediatorDid?.takeIf { it.startsWith("did:") }?.let { own += it.substringBefore('#') }
            sql.query("SELECT participants FROM conversations WHERE id IN ($PLAIN_CONVERSATIONS)") { cursor ->
                while (cursor.next()) {
                    if (!cursor.isNull(0)) own += ConversationMapper.currentUserIds(cursor.text(0))
                }
            }
            for (ownDidQuery in OWN_DID_QUERIES) {
                sql.query(ownDidQuery) { cursor ->
                    while (cursor.next()) {
                        for (i in 0 until cursor.columnCount) if (!cursor.isNull(i)) own += cursor.text(i)
                    }
                }
            }
            for (value in pendingConnectionValues) {
                try {
                    collectDids(value, own)
                } catch (_: ExportScopeException) {
                    // An unreadable record names no DID; its keys, if any, stay out.
                }
            }
            return ExportScope(whistle, own)
        }

        /** The columns of carried non-whistle rows that hold a DID of ours. */
        private val OWN_DID_QUERIES = listOf(
            "SELECT did FROM mailboxes",
            "SELECT link_our_did FROM own_devices",
            "SELECT group_did FROM group_members WHERE is_self = 1 AND $NOT_WHISTLE_GROUP",
            "SELECT our_group_did FROM ended_group_memberships WHERE $NOT_WHISTLE_GROUP",
            "SELECT our_group_did FROM group_leave_outbox WHERE $NOT_WHISTLE_GROUP",
            "SELECT our_group_did FROM group_remove_outbox WHERE $NOT_WHISTLE_GROUP",
            "SELECT our_group_did, our_pairwise_did FROM group_invite_answer_outbox WHERE $NOT_WHISTLE_GROUP",
            "SELECT inviter_group_did, accepter_group_did FROM group_invites WHERE $NOT_WHISTLE_GROUP",
        )

        /** Builds a scope from known DIDs, for tests. */
        fun ofDids(whistle: Set<String>, own: Set<String> = emptySet()): ExportScope = ExportScope(whistle, own)

        private fun participantDids(json: String?): Set<String> {
            if (json == null) throw ExportScopeException("A whistle conversation has no participants")
            // The same reader the whistle code uses, so a DID is judged by the form the app uses.
            val ids = ConversationMapper.participantIds(json)
            if (ids.isEmpty() || ids.any { it.isBlank() }) throw ExportScopeException("A whistle conversation's participants cannot be read")
            return ids.toSet()
        }

        /**
         * The whistle DID a `whistle_accounts` entry names in its value.
         *
         * @throws ExportScopeException when the value is no stored record with a `did` field
         */
        fun whistleAccountDid(value: ByteArray): String {
            val did = try {
                storedObject(value).optString("did")
            } catch (e: JSONException) {
                throw ExportScopeException("A whistle account record cannot be read", e)
            }
            if (!did.startsWith("did:")) throw ExportScopeException("A whistle account record names no DID")
            return did
        }

        /**
         * The record a value written through the store's `insert` holds. The store keeps such a
         * value as the JSON encoding of its text, so the object is inside a string literal.
         */
        private fun storedObject(value: ByteArray): JSONObject {
            val record = JSONTokener(value.toString(Charsets.UTF_8)).nextValue() as? String
                ?: throw JSONException("Value is not a stored string")
            return JSONObject(record)
        }

        /** Every string of a pending-whistle record that looks like a DID. */
        private fun collectDids(value: ByteArray, into: MutableSet<String>) {
            try {
                collect(storedObject(value), into)
            } catch (e: JSONException) {
                // The index record is a JSON object too; anything else is a record we cannot judge.
                throw ExportScopeException("A pending whistle record cannot be read", e)
            }
        }

        private fun collect(node: Any?, into: MutableSet<String>) {
            when (node) {
                is String -> if (node.startsWith("did:")) into += node.substringBefore('#')
                is JSONObject -> node.memberNames().forEach { collect(node.opt(it), into) }
                is JSONArray -> for (i in 0 until node.length()) collect(node.opt(i), into)
            }
        }
    }
}

/** The navia store categories the archive carries, and the one it only reads. */
internal object NaviaCategory {
    const val SECRET = "secret"
    const val PENDING_CONNECTIONS = "pending_connections"
    const val PENDING_WHISTLES = "pending_whistles"

    /** The registry of whistle accounts, read for its keys (the DIDs) and never written to the archive. */
    const val WHISTLE_ACCOUNTS = "whistle_accounts"

    /** The registry of mailbox accounts, carried: a restored phone has to know its mailbox DIDs apart from the main account's. */
    const val MAILBOX_ACCOUNTS = "mailbox_accounts"

    /** Carried as they are (the `secret` ones after the whistle filter). */
    val CARRIED = listOf(SECRET, PENDING_CONNECTIONS, MAILBOX_ACCOUNTS)
}
