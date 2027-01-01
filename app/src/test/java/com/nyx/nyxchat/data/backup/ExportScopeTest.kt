package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.data.backup.Seed.BOB
import com.nyx.nyxchat.data.backup.Seed.ME
import com.nyx.nyxchat.data.backup.Seed.OPENER
import com.nyx.nyxchat.data.backup.Seed.ORG
import com.nyx.nyxchat.data.backup.Seed.WHISTLE_ME
import com.nyx.nyxchat.data.navia.NaviaManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The whistle exclusion: the privacy-critical path of the archive. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ExportScopeTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var kit: BackupKit

    @Before
    fun setUp() {
        kit = BackupKit(tmp.newFolder())
    }

    @After
    fun tearDown() = kit.close()

    private fun pendingValues(): List<ByteArray> = kit.navia.categories["pending_whistles"]?.values?.toList() ?: emptyList()

    private fun scope() = runBlocking {
        kit.backupDatabase.transaction {
            ExportScope.load(
                this,
                pendingValues(),
                kit.navia.categories["whistle_accounts"]?.values?.map(ExportScope::whistleAccountDid) ?: emptyList(),
                kit.navia.categories["pending_connections"]?.values?.toList() ?: emptyList(),
                ME,
            )
        }
    }

    private fun rowsKept(table: String): List<Map<String, Any?>> {
        val scope = scope()
        val spec = scope.tables.first { it.name == table }
        val sql = "SELECT * FROM $table" + (spec.where?.let { " WHERE $it" } ?: "")
        val kept = ArrayList<Map<String, Any?>>()
        runBlocking {
            kit.backupDatabase.transaction {
                query(sql) { c ->
                    while (c.next()) RowCodec.readRow(c).let { if (scope.keepRow(spec, it)) kept += it }
                }
            }
        }
        return kept
    }

    @Test
    fun `should carry every table of the real schema except the excluded ones, and none by accident`() {
        // The exported schema of the newest version is what AppDatabase builds, so a new entity shows up here.
        val dir = java.io.File("schemas/com.nyx.nyxchat.data.local.database.AppDatabase")
        val newest = dir.listFiles { f -> f.name.endsWith(".json") }!!.maxByOrNull { it.nameWithoutExtension.toInt() }!!
        val entities = org.json.JSONObject(newest.readText()).getJSONObject("database").getJSONArray("entities")
        val tablesInSchema = (0 until entities.length()).map { entities.getJSONObject(it).getString("tableName") }.toSet()
        val decided = ExportScope.TABLES.map { it.name }.toSet() + ExportScope.EXCLUDED_TABLES

        // A new table forces a decision here: carry it, or exclude it on purpose.
        assertEquals(tablesInSchema, decided)
        assertEquals(
            setOf("whistle_features", "inbox_journal", "pending_invitations", "message_pending_ops", "group_pending_frames", "chat_delete_outbox", "ratchet_accounts", "ratchet_sessions", "ratchet_peers", "hidden_code", "account", "calls", "call_seen", "group_calls", "group_ring_keys", "pay_tokens", "pay_pending_issue", "pay_funded", "pay_parked", "spares_in", "spares_out", "sync_outbox", "pending_unlinks", "device_closings", "sync_revs", "diag_event"),
            ExportScope.EXCLUDED_TABLES,
        )
        assertEquals(ExportScope.TABLES.size, ExportScope.TABLES.map { it.name }.toSet().size)
    }

    @Test
    fun `should list the tables in foreign key order`() {
        val order = ExportScope.TABLES.map { it.name }
        fun before(parent: String, child: String) = assertTrue("$parent before $child", order.indexOf(parent) < order.indexOf(child))
        before("conversations", "messages")
        before("messages", "link_preview_thumbs")
        before("messages", "message_recipients")
        before("messages", "attachments")
        before("attachments", "attachment_previews")
    }

    @Test
    fun `should leave out a whistle conversation, its messages, attachments, previews, thumbs and recipients`() {
        Seed.populate(kit, whistle = true)

        assertEquals(listOf("c-direct", "c-group"), rowsKept("conversations").map { it["id"] }.sortedBy { it.toString() })
        assertEquals(setOf("m1", "m2", "m3", "g1"), rowsKept("messages").map { it["id"] }.toSet())
        assertEquals(listOf("m1"), rowsKept("link_preview_thumbs").map { it["message_id"] })
        assertEquals(listOf("g1"), rowsKept("message_recipients").map { it["message_id"] })
        assertEquals(listOf("att-1"), rowsKept("attachments").map { it["id"] })
        assertEquals(listOf("att-1"), rowsKept("attachment_previews").map { it["attachment_id"] })
    }

    @Test
    fun `should carry the note to self, its messages and attachments, as a plain conversation`() {
        Seed.populate(kit, whistle = true)
        kit.put(
            "conversations", "id" to "c-note", "display_name" to null, "participants" to BackupKit.participants("note-to-self-me"), "unread_count" to 0,
            "is_pinned" to true, "timestamp" to 5L, "type" to "NOTE_TO_SELF", "status" to "ACTIVE",
        )
        kit.put(
            "messages", "id" to "note-1", "wire_id" to "note-1", "conversation_id" to "c-note", "sender_id" to "note-to-self-me", "wire_sender_id" to "note-to-self-me",
            "content" to "remember", "timestamp" to 5L, "status" to "SENT", "type" to "TEXT",
        )

        assertEquals(listOf("c-direct", "c-group", "c-note"), rowsKept("conversations").map { it["id"] }.sortedBy { it.toString() })
        assertTrue("note-1" in rowsKept("messages").map { it["id"] })
        // The note's placeholder id is no DID, so no key of the Navia store can be taken for it
        assertFalse(scope().keepSecret("note-to-self-me#key-1"))
    }

    @Test
    fun `should leave out the contact and peer features of a whistle DID`() {
        Seed.populate(kit, whistle = true)
        Seed.naviaStore(kit, whistle = true)

        assertEquals(listOf(BOB), rowsKept("contacts").map { it["did"] })
    }

    @Test
    fun `should leave out a conversation whose type is unknown or missing`() {
        kit.put(
            "conversations", "id" to "c-odd", "display_name" to "odd", "participants" to BackupKit.participants("did:peer:odd-me", "did:peer:odd-peer"),
            "unread_count" to 0, "is_pinned" to false, "timestamp" to 1L, "type" to "SOMETHING_NEW", "status" to "ACTIVE",
        )
        kit.put(
            "messages",
            "id" to "odd-1",
            "wire_id" to "odd-1",
            "conversation_id" to "c-odd",
            "sender_id" to "x", "wire_sender_id" to "x",
            "content" to "c",
            "timestamp" to 1L,
            "status" to "SENT",
            "type" to "TEXT",
        )

        assertTrue(rowsKept("conversations").isEmpty())
        assertTrue(rowsKept("messages").isEmpty())
        assertTrue(scope().keepSecret("did:peer:odd-me#key-1").not())
    }

    @Test
    fun `should keep group rows, including an invite for a group with no conversation yet, and drop rows of a non group conversation`() {
        Seed.populate(kit, whistle = true)
        kit.put(
            "group_members", "group_id" to "c-whistle", "group_did" to "did:peer:x", "display_name" to "x", "is_self" to false,
            "added_at" to 1L, "added_by_did" to null, "left_at" to null, "left_reason" to null, "admin_did" to null,
        )

        assertEquals(listOf("c-group"), rowsKept("group_members").map { it["group_id"] })
        assertEquals(listOf("g-pending"), rowsKept("incoming_group_invites").map { it["group_id"] })
    }

    @Test
    fun `should leave out an invite that still waits for its turn, which an app that does not know the state cannot read`() {
        for (status in listOf("PENDING", "QUEUED")) {
            kit.put(
                "group_invites", "id" to "i-$status", "group_id" to "c-group", "invitee_pairwise_did" to "did:peer:$status", "inviter_group_did" to "did:peer:us",
                "nonce" to "n-$status", "contact_name" to "x", "created_at" to 1L, "status" to status,
            )
        }

        assertEquals(listOf("i-PENDING"), rowsKept("group_invites").map { it["id"] })
    }

    private fun putMessage(id: String, ttl: Long? = null, viewOnce: Boolean = false, conversation: String = "c-direct", status: String = "DELIVERED") = kit.put(
        "messages", "id" to id, "wire_id" to id, "conversation_id" to conversation, "sender_id" to BOB, "wire_sender_id" to BOB,
        "content" to "text", "timestamp" to 9L, "status" to status, "type" to "TEXT", "ttl_secs" to ttl, "view_once" to viewOnce,
    )

    @Test
    fun `should leave out a scheduled message, which restored elsewhere would be sent there as well`() {
        Seed.populate(kit, whistle = false)
        putMessage("sent")
        putMessage("later", status = "SCHEDULED")

        val kept = rowsKept("messages").map { it["id"] }
        assertTrue("sent" in kept)
        assertFalse("later" in kept)
    }

    @Test
    fun `should leave out a message with a lifetime and a view-once one, with their reactions`() {
        Seed.populate(kit, whistle = false)
        putMessage("plain")
        putMessage("timed", ttl = 3_600)
        putMessage("once", viewOnce = true)
        for (id in listOf("plain", "timed", "once")) kit.put("message_reactions", "message_id" to id, "reactor_did" to BOB, "emoji" to "x", "at" to 1L)

        assertTrue("plain" in rowsKept("messages").map { it["id"] })
        assertFalse("timed" in rowsKept("messages").map { it["id"] })
        assertFalse("once" in rowsKept("messages").map { it["id"] })
        assertEquals(listOf("plain"), rowsKept("message_reactions").map { it["message_id"] })
    }

    @Test
    fun `should carry the tombstones and the control outbox of a plain conversation, and never the parked ops`() {
        Seed.populate(kit, whistle = true)
        kit.put("message_tombstones", "sender_did" to BOB, "message_id" to "gone", "conversation_id" to "c-direct", "created_at" to 1L, "purge_at" to null)
        kit.put("message_tombstones", "sender_did" to BOB, "message_id" to "whistle-gone", "conversation_id" to "c-whistle", "created_at" to 1L, "purge_at" to null)
        kit.put("message_control_outbox", "kind" to "DELETE", "conversation_id" to "c-direct", "target_sender_did" to ME, "target_wire_id" to "m1", "recipient_did" to BOB, "queued_at" to 1L, "payload" to null)
        kit.put("message_pending_ops", "target_sender_did" to BOB, "target_wire_id" to "later", "kind" to "REACTION", "actor_did" to BOB, "conversation_id" to "c-direct", "payload" to "{}", "at" to 1L, "received_at" to 1L)

        assertEquals(listOf("gone"), rowsKept("message_tombstones").map { it["message_id"] })
        assertEquals(1, rowsKept("message_control_outbox").size)
        assertFalse(scope().tables.any { it.name == "message_pending_ops" })
        assertTrue("message_pending_ops" in ExportScope.EXCLUDED_TABLES)
    }

    @Test
    fun `should carry the entered codes and no token, reserved or not, and no pending state`() {
        kit.put("pay_tokens", "epoch" to "2099-01", "token" to "keep".toByteArray(), "state" to "FRESH", "reserved_did" to "did:bob", "reserved_kind" to "in")
        kit.put("pay_codes", "kind" to "code", "code" to "CODE-1")

        assertEquals(1, rowsKept("pay_codes").size)
        assertFalse(scope().tables.any { it.name in setOf("pay_tokens", "pay_pending_issue", "pay_funded", "pay_parked") })
        assertTrue(ExportScope.EXCLUDED_TABLES.containsAll(setOf("pay_tokens", "pay_pending_issue", "pay_funded", "pay_parked")))
    }

    @Test
    fun `should never carry the inbound journal or the waiting invitations`() {
        Seed.populate(kit, whistle = true)
        assertEquals(2L, kit.count("inbox_journal"))
        assertEquals(1L, kit.count("pending_invitations"))
        assertFalse(scope().tables.any { it.name == "inbox_journal" || it.name == "pending_invitations" })
        assertTrue(ExportScope.EXCLUDED_TABLES.containsAll(setOf("inbox_journal", "pending_invitations")))
    }

    @Test
    fun `should never carry the ratchet accounts, sessions or pinned peer keys`() {
        kit.put("ratchet_accounts", "our_did" to "did:peer:me-p", "account" to ByteArray(8), "created_at" to 1L)
        kit.put(
            "ratchet_sessions",
            "session_id" to "s1",
            "our_did" to "did:peer:me-p",
            "peer_did" to "did:peer:bob-p",
            "session" to ByteArray(8),
            "created_at" to 1L,
            "last_rx_at" to 1L,
        )
        kit.put(
            "ratchet_peers",
            "our_did" to "did:peer:me-p",
            "peer_did" to "did:peer:bob-p",
            "peer_ik" to ByteArray(32),
            "last_init_time" to 0L,
            "init_sent_at" to 0L,
        )
        assertEquals(1L, kit.count("ratchet_accounts"))
        assertEquals(1L, kit.count("ratchet_sessions"))
        assertEquals(1L, kit.count("ratchet_peers"))
        assertFalse(scope().tables.any { it.name.startsWith("ratchet_") })
        assertTrue(ExportScope.EXCLUDED_TABLES.containsAll(setOf("ratchet_accounts", "ratchet_sessions", "ratchet_peers")))
    }

    @Test
    fun `should never carry whistle_features`() {
        Seed.populate(kit, whistle = true)
        assertEquals(1L, kit.count("whistle_features"))
        assertFalse(scope().tables.any { it.name == "whistle_features" })
    }

    @Test
    fun `should keep out every secret of a whistle DID, from the conversation and from a pending record`() {
        Seed.populate(kit, whistle = true)
        Seed.naviaStore(kit, whistle = true)
        val scope = scope()

        assertFalse(scope.keepSecret("$WHISTLE_ME#key-1"))
        assertFalse(scope.keepSecret("$WHISTLE_ME#key-2"))
        assertFalse(scope.keepSecret("$ORG#key-1"))
        assertFalse(scope.keepSecret("$OPENER#key-1"))
        assertTrue(scope.keepSecret("$ME#key-1"))
        assertTrue(scope.keepSecret("did:peer:me-g#key-2"))
        assertTrue(scope.keepSecret("did:peer:invite#key-1"))
    }

    @Test
    fun `should not carry an orphaned key that no carried row names, a whistle key whose rows are gone included`() {
        Seed.populate(kit, whistle = false)
        Seed.naviaStore(kit, whistle = false)
        // A whistle thread was deleted: no conversation, no pending record, only its two keys remain.
        kit.navia.put("secret", "did:peer:gone-whistle#key-1", "k1")
        kit.navia.put("secret", "did:peer:gone-whistle#key-2", "k2")
        val scope = scope()

        assertFalse(scope.keepSecret("did:peer:gone-whistle#key-1"))
        assertFalse(scope.keepSecret("did:peer:gone-whistle#key-2"))
        assertFalse(scope.keepSecret("did:peer:orphan#key-1"))
        assertTrue(scope.keepSecret("$ME#key-1"))
    }

    @Test
    fun `should leave out a secret it cannot classify`() {
        val scope = scope()
        assertFalse(scope.keepSecret("not-a-did-key"))
        assertFalse(scope.keepSecret(""))
        assertFalse(scope.keepSecret("#key-1"))
        assertFalse(scope.keepSecret("did:#key-1"))
        assertFalse(scope.keepSecret("$ME"))
    }

    @Test
    fun `should drop a carried navia entry that names a whistle DID`() {
        val scope = ExportScope.ofDids(setOf(WHISTLE_ME))
        assertFalse(scope.keepNaviaEntry("pending_connections", "k", "{\"did\":\"$WHISTLE_ME\"}".toByteArray()))
        assertTrue(scope.keepNaviaEntry("pending_connections", "k", "{\"did\":\"$BOB\"}".toByteArray()))
    }

    @Test
    fun `should take a closed whistle's DID from the registry value, whatever the key is`() {
        // The registry is keyed by a digest of the DID; the DID is in the value.
        val did = "did:peer:2.closed-whistle"
        kit.navia.insert("whistle_accounts", NaviaManager.whistleAccountKey(did), """{"did":"$did","established":true}""")
        val scope = scope()

        assertFalse(scope.keepNaviaEntry("pending_connections", "k", "{\"did\":\"$did\"}".toByteArray()))
        assertFalse(scope.keepSecret("$did#key-1"))
        assertTrue(scope.keepNaviaEntry("pending_connections", "k", "{\"did\":\"$BOB\"}".toByteArray()))
    }

    @Test
    fun `should read the DID of a stored whistle account record and refuse any other value`() {
        val refused = listOf(
            """{"did":"did:peer:w"}""", // the object itself: Navia's insert never leaves one
            storedForm("""{"established":true}"""),
            storedForm("""{"did":"w"}"""),
            "not json",
        )
        for (value in refused) {
            assertThrows(value, ExportScopeException::class.java) { ExportScope.whistleAccountDid(value.toByteArray()) }
        }
        assertEquals("did:peer:w", ExportScope.whistleAccountDid(storedForm("""{"did":"did:peer:w","established":false}""").toByteArray()))
    }

    @Test
    fun `should stop the export when a whistle conversation's participants cannot be read`() {
        kit.put(
            "conversations", "id" to "c-bad", "display_name" to "bad", "participants" to "not json", "unread_count" to 0,
            "is_pinned" to false, "timestamp" to 1L, "type" to "WHISTLE", "status" to "ACTIVE",
        )
        try {
            scope()
            fail()
        } catch (_: ExportScopeException) {
        }
    }

    @Test
    fun `should stop the export when a pending whistle record cannot be read`() {
        for (value in listOf("not json", """{"whistle_did":"$OPENER"}""")) {
            kit.navia.put("pending_whistles", "n", value)
            assertThrows(value, ExportScopeException::class.java) { scope() }
        }
    }

    private fun rowsOf(scope: ExportScope, table: String): List<Map<String, Any?>> {
        val spec = scope.tables.first { it.name == table }
        val sql = "SELECT * FROM $table" + (spec.where?.let { " WHERE $it" } ?: "")
        val kept = ArrayList<Map<String, Any?>>()
        runBlocking {
            kit.backupDatabase.transaction {
                query(sql) { c ->
                    while (c.next()) RowCodec.readRow(c).let { if (scope.keepRow(spec, it)) kept += it }
                }
            }
        }
        return kept
    }

    @Test
    fun `the link scope carries the chats and the device directory and no message, attachment or queued frame`() {
        Seed.populate(kit, whistle = true)

        val link = scope().link()

        assertEquals(
            setOf("contacts", "conversations", "conversation_avatars", "contact_pictures", "account_avatar", "message_tombstones", "device_lists", "devices", "own_devices", "group_invites", "incoming_group_invites", "group_members", "ended_group_memberships"),
            link.tables.map { it.name }.toSet(),
        )
        assertEquals(listOf("c-direct", "c-group"), rowsOf(link, "conversations").map { it["id"] }.sortedBy { it.toString() })
    }

    @Test
    fun `the link scope carries no secret and no navia entry of any category`() {
        Seed.populate(kit, whistle = false)
        Seed.naviaStore(kit, whistle = false)
        val link = scope().link()

        assertTrue(scope().keepSecret("$ME#key-1"))
        assertFalse(link.keepSecret("$ME#key-1"))
        assertFalse(link.keepSecret("did:peer:me-g#key-1"))
        for (category in NaviaCategory.CARRIED) assertFalse(category, link.keepNaviaEntry(category, "did:peer:invite", ByteArray(4)))
    }

    @Test
    fun `the link scope keeps a whistle contact out as the full scope does`() {
        Seed.populate(kit, whistle = true)
        Seed.naviaStore(kit, whistle = true)

        assertEquals(listOf(BOB), rowsOf(scope().link(), "contacts").map { it["did"] })
    }

    @Test
    fun `the link scope carries the own devices table empty, a link pair belongs to the two devices that made it`() {
        kit.put("own_devices", "id" to "d1", "name" to "Tablet", "platform" to "android", "main" to false, "link_our_did" to "did:peer:l1", "link_peer_did" to "did:peer:l2")

        assertEquals(1, rowsOf(scope(), "own_devices").size)
        assertEquals(0, rowsOf(scope().link(), "own_devices").size)
    }

    @Test
    fun `the history scope carries the messages of plain chats with their items, and nothing of a whistle`() {
        Seed.populate(kit, whistle = true)

        val history = scope().history()

        assertEquals(setOf("messages", "message_reactions", "link_preview_thumbs", "message_recipients", "attachments", "attachment_previews"), history.tables.map { it.name }.toSet())
        assertEquals(setOf("m1", "m2", "m3", "g1"), rowsOf(history, "messages").map { it["id"] }.toSet())
        assertEquals(listOf("att-1"), rowsOf(history, "attachments").map { it["id"] })
    }

    @Test
    fun `the history scope leaves out a message still sending and an item that is mid transfer`() {
        Seed.populate(kit, whistle = false, inFlight = true)

        val history = scope().history()

        val messages = rowsOf(history, "messages").map { it["id"] }
        assertFalse("s1" in messages)
        assertTrue("s2" in messages)
        assertEquals(listOf("att-1"), rowsOf(history, "attachments").map { it["id"] })
    }

    @Test
    fun `the history scope carries no secret and no navia entry`() {
        Seed.populate(kit, whistle = false)
        Seed.naviaStore(kit, whistle = false)
        val history = scope().history()

        assertFalse(history.keepSecret("$ME#key-1"))
        for (category in NaviaCategory.CARRIED) assertFalse(category, history.keepNaviaEntry(category, "did:peer:invite", ByteArray(4)))
    }
}
