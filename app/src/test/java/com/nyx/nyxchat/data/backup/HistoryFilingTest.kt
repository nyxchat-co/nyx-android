package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.domain.backup.BackupKeySource
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.sync.SyncWire
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/** What a linked device makes of the history its main device hands over, whenever it comes and however often. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class HistoryFilingTest {

    @get:Rule val folder = TemporaryFolder()

    private lateinit var main: BackupKit
    private lateinit var linked: BackupKit

    private val key = ByteArray(32) { 7 }

    @Before
    fun setUp() {
        main = BackupKit(folder.newFolder("main"))
        linked = BackupKit(folder.newFolder("linked")).apply { setupComplete = true }
        for (kit in listOf(main, linked)) kit.chat()
    }

    @After
    fun tearDown() {
        main.close()
        linked.close()
    }

    @Test
    fun `a history filed again changes nothing, not even what was deleted since`() = runTest {
        main.received("r1", "hello", at = 1)
        main.sent("s1", "hi", at = 2)
        main.photo("r2", at = 3)
        main.put("message_reactions", "message_id" to "main-r1", "reactor_did" to Seed.ME, "emoji" to "+", "at" to 5L)
        hand()
        assertEquals(listOf("hello", "hi", "photo"), linked.contents())
        assertEquals(1, linked.count("message_reactions"))
        assertEquals(setOf("r2.nyxb"), linked.attachmentFiles().keys)

        // A cleared chat leaves no tombstone, so only the other messages tell that this history was here
        linked.raw().execSQL("DELETE FROM messages WHERE wire_id IN ('r1', 's1')")
        linked.received("r3", "live", at = 4)
        main.received("r3", "live", at = 4)
        val before = linked.everything()
        hand()

        assertEquals(before, linked.everything())
    }

    @Test
    fun `messages that came or left here before the history stay one each and in order`() = runTest {
        main.received("r1", "old", at = 1)
        main.received("r2", "live", at = 3)
        main.received("s1", "sent here", at = 4, from = Seed.ME, fromSync = true)
        main.sent("s2", "sent there", at = 5)
        main.sent("s0", "old answer", at = 2)
        linked.received("r2", "live", at = 3)
        linked.sent("s1", "sent here", at = 4)
        linked.received("s2", "sent there", at = 5, from = Seed.ME, fromSync = true)
        val held = linked.dump("messages")
        val chat = linked.dump("conversations")

        hand()

        assertEquals(listOf("old", "old answer", "live", "sent here", "sent there"), linked.contents())
        assertEquals(held, linked.dump("messages").filter { it["content"] !in setOf("old", "old answer") })
        assertEquals(chat, linked.dump("conversations"))
    }

    @Test
    fun `a message whose sender moved to a new DID on one of the two devices is held once`() = runTest {
        main.received("r1", "live", at = 1, from = "did:peer:bob-new")
        linked.received("r1", "live", at = 1)

        hand()

        assertEquals(listOf("live"), linked.contents())
    }

    @Test
    fun `what was deleted here does not come back`() = runTest {
        main.received("r1", "deleted", at = 1)
        main.received("s1", "sent here and deleted", at = 2, from = Seed.ME, fromSync = true)
        main.received("r2", "kept", at = 3)
        linked.put("message_tombstones", "sender_did" to Seed.BOB, "message_id" to "r1", "conversation_id" to CHAT, "created_at" to T, "purge_at" to T + 30 * DAY)
        linked.put("own_devices", "id" to "d1", "name" to "Phone", "platform" to "android", "main" to true, "link_our_did" to "did:peer:l1", "link_peer_did" to "did:peer:l2")
        linked.put("sync_outbox", "own_device_id" to "d1", "item" to SyncWire.encode(SyncItem.LocalDelete(CHAT, listOf("s1"))).toString(), "queued_at" to T)

        hand()

        assertEquals(listOf("kept"), linked.contents())
    }

    @Test
    fun `a line both devices wrote for one event is kept once, an older one that says the same stays`() = runTest {
        main.line("main-old", "timer", at = -90 * DAY)
        main.line("main-line", "timer", at = 10)
        main.line("main-only", "renamed", at = 20)
        linked.line("here-line", "timer", at = 12)

        hand()

        assertEquals(listOf("main-old", "here-line", "main-only"), linked.ids())
    }

    @Test
    fun `old messages raise no unread count and are read beyond it`() = runTest {
        linked.raw().execSQL("UPDATE conversations SET unread_count = 2")
        linked.received("r4", "live", at = 4, status = MessageStatus.DELIVERED)
        for (n in 1..3) main.received("r$n", "message $n", at = n.toLong(), status = MessageStatus.DELIVERED)
        main.received("r4", "live", at = 4, status = MessageStatus.DELIVERED)

        hand()

        val unread = linked.dump("messages").filter { it["status"] != "READ" }.map { it["content"] }
        assertEquals(setOf("message 3", "live"), unread.toSet())
        assertEquals(2L, linked.dump("conversations").single()["unread_count"])
    }

    @Test
    fun `this device never sends what the main device sent or still owes`() = runTest {
        main.sent("s1", "delivered", at = 1)
        main.sent("s2", "failed", at = 2, status = MessageStatus.FAILED)
        main.sent("s3", "to a group", at = 3)
        main.put("message_recipients", "message_id" to "s3", "recipient_did" to "did:peer:carol", "status" to "SENT", "updated_at" to T)
        main.put("message_recipients", "message_id" to "s3", "recipient_did" to "did:peer:dave", "status" to "AWAITING_SESSION", "updated_at" to T)

        hand()

        assertEquals(listOf("delivered", "to a group"), linked.contents())
        val dao = linked.database.messageDao()
        val sent = listOf("SENT", "DELIVERED", "READ", "FAILED")
        assertEquals(emptyList<Any>(), dao.getOwnMessagesSince(CHAT, Seed.BOB, sent, 0, sent, 0, 10))
        assertEquals(emptyList<Any>(), dao.getRecipientRowsSince("did:peer:carol", sent, 0, sent, 0, 10))
        assertEquals(emptyList<Any>(), dao.getAllAwaitingRecipientRows())
    }

    @Test
    fun `a file lost between the rows and the files comes with the next history, and one that is here is left`() = runTest {
        main.photo("r1", at = 1)
        main.photo("r2", at = 2)
        hand()
        linked.file("r1.nyxb").delete()
        linked.file("r2.nyxb", "here".toByteArray())

        hand()

        assertArrayEquals("photo r1".toByteArray(), linked.attachmentFiles()["r1.nyxb"])
        assertArrayEquals("here".toByteArray(), linked.attachmentFiles()["r2.nyxb"])
    }

    @Test
    fun `a history cut before its rows are in leaves nothing, and the next one brings it whole`() = runTest {
        main.photo("r1", at = 1)
        main.photo("r2", at = 2)
        val cut = object : BackupDatabase by linked.backupDatabase {
            override suspend fun <T> transaction(block: suspend RawSql.() -> T): T = linked.backupDatabase.transaction {
                block().also { if (query("SELECT 1 FROM messages") { it.next() }) throw IOException("cut") }
            }
        }

        assertTrue(runCatching { hand(cut) }.exceptionOrNull() is BackupException)
        assertEquals(emptyList<Any>(), linked.contents())
        assertEquals(emptySet<String>(), linked.attachmentFiles().keys)

        // A process that dies there cannot take its files back
        linked.file("r1.nyxb", "half".toByteArray())
        hand()
        assertEquals(listOf("photo", "photo"), linked.contents())
        assertArrayEquals("photo r1".toByteArray(), linked.attachmentFiles()["r1.nyxb"])
        assertArrayEquals("photo r2".toByteArray(), linked.attachmentFiles()["r2.nyxb"])
    }

    @Test
    fun `a disk with no room for a file files no message, and takes back the files that found room`() = runTest {
        main.photo("r1", at = 1)
        main.photo("r2", at = 2)
        val inTheWay = File(linked.attachmentsDir, "r2.nyxb/x").apply { parentFile.mkdirs() }.also { it.writeText("x") }

        assertTrue(runCatching { hand() }.exceptionOrNull() is BackupException)
        assertEquals(emptyList<Any>(), linked.contents())
        assertFalse(File(linked.attachmentsDir, "r1.nyxb").exists())

        inTheWay.parentFile.deleteRecursively()
        hand()
        assertEquals(setOf("r1.nyxb", "r2.nyxb"), linked.attachmentFiles().keys)
    }

    private suspend fun hand(into: BackupDatabase = linked.backupDatabase) {
        val archive = BackupKit.bytesOf { out -> kotlinx.coroutines.runBlocking { main.exporter().exportHistory(out, BackupKeySource.Session(key)) {} } }
        linked.importer(into).restoreHistory(BackupKit.streamOf(archive), BackupKeySource.Session(key)) {}
    }

    private fun BackupKit.chat() = put(
        "conversations", "id" to CHAT, "display_name" to "Bob", "participants" to BackupKit.participants(Seed.ME, Seed.BOB),
        "unread_count" to 0, "is_pinned" to false, "timestamp" to T, "type" to "DIRECT", "status" to "ACTIVE",
    )

    /** A message stored on arrival, from Bob or from another device of ours: each device gives it a row id of its own. */
    private fun BackupKit.received(wireId: String, content: String, at: Long, from: String = Seed.BOB, fromSync: Boolean = false, status: MessageStatus = MessageStatus.READ, type: String = "TEXT") = message("${if (this === main) "main" else "here"}-$wireId", wireId, from, content, at, status, type, fromSync)

    private fun BackupKit.sent(id: String, content: String, at: Long, status: MessageStatus = MessageStatus.SENT) = message(id, id, Seed.ME, content, at, status)

    private fun BackupKit.line(id: String, content: String, at: Long) = message(id, id, "", content, at, MessageStatus.READ, type = "SYSTEM")

    private fun BackupKit.message(id: String, wireId: String, from: String, content: String, at: Long, status: MessageStatus, type: String = "TEXT", fromSync: Boolean = false) = put(
        "messages", "id" to id, "wire_id" to wireId, "conversation_id" to CHAT, "sender_id" to from, "wire_sender_id" to from.ifEmpty { id },
        "content" to content, "timestamp" to T + at, "status" to status.name, "type" to type, "from_sync" to fromSync,
    )

    private fun BackupKit.photo(wireId: String, at: Long) {
        received(wireId, "photo", at, type = "ATTACHMENT")
        val (table, row) = Seed.attachment("att-$wireId", "main-$wireId", CHAT, T + at, 0, "AVAILABLE", localFile = "$wireId.nyxb")
        put(table, *row)
        file("$wireId.nyxb", "photo $wireId".toByteArray())
    }

    private fun BackupKit.inOrder() = dump("messages").sortedWith(compareBy({ it["timestamp"] as Long }, { it["id"] as String }))

    private fun BackupKit.contents() = inOrder().map { it["content"] }

    private fun BackupKit.ids() = inOrder().map { it["id"] }

    private fun BackupKit.everything() = BackupKit.ALL_TABLES.associateWith(::dump) to attachmentFiles().mapValues { it.value.toList() }

    private companion object {
        const val CHAT = "c-1"
        const val DAY = 24L * 60 * 60 * 1000
        const val T = 1_800_000_000_000L - DAY
    }
}
