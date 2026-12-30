package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.domain.auth.ChatsDamagedException
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import com.nyx.nyxchat.domain.backup.BackupKeySource
import com.nyx.nyxchat.domain.backup.BackupSummary
import kotlinx.coroutines.test.runTest
import org.junit.After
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class BackupDamageTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var source: BackupKit
    private lateinit var target: BackupKit

    @Before
    fun setUp() {
        source = BackupKit(tmp.newFolder("src"), prefs = FakePrefsStore(BackupPrefs(strings = mapOf("display_name" to "Alice"))))
        target = BackupKit(tmp.newFolder("dst"))
        Seed.populate(source, whistle = false)
        repeat(1000) { n ->
            source.put(
                "messages",
                "id" to "n$n", "wire_id" to "n$n", "conversation_id" to "c-direct", "sender_id" to Seed.BOB, "wire_sender_id" to Seed.BOB,
                "content" to "number $n", "timestamp" to 3000L + n, "status" to "DELIVERED", "type" to "TEXT",
            )
        }
    }

    @After
    fun tearDown() {
        source.close()
        target.close()
    }

    private suspend fun backup(database: BackupDatabase, key: BackupKeySource = BackupKit.passphrase()): Pair<ByteArray, BackupSummary> {
        val out = ByteArrayOutputStream()
        val summary = source.exporter(database).export(out, key, includeMedia = true) {}
        return out.toByteArray() to summary
    }

    @Test
    fun `a backup file leaves damaged messages and what hangs off them out, says so, and restores`() = runTest {
        // Damage at the start, in a stretch of the middle and at the very end; m3 carries the attachment, its preview and its file
        val lost = setOf("m1", "m3", "n999") + (300..420).map { "n$it" }
        val database = DamagedDatabase(source.backupDatabase, mapOf("messages" to lost), takenByAnother = 1)

        val (bytes, summary) = backup(database)
        target.importer().restore(ByteArrayInputStream(bytes), BackupKit.passphrase()) {}

        assertTrue(summary.incomplete)
        assertEquals(source.dump("messages").filter { it["id"] !in lost }, target.dump("messages"))
        assertEquals(emptyList<Any>(), target.dump("link_preview_thumbs"))
        assertEquals(listOf("g1"), target.dump("message_recipients").map { it["message_id"] })
        assertEquals(emptyList<Any>(), target.dump("attachments"))
        assertEquals(emptyList<Any>(), target.dump("attachment_previews"))
        assertTrue(target.attachmentFiles().isEmpty())
        assertEquals(source.dump("contacts"), target.dump("contacts"))
        assertEquals(source.dump("group_members"), target.dump("group_members"))
    }

    @Test
    fun `the rows that read between two damaged places are kept, with the index or without it`() = runTest {
        // A short stretch that reads, then damage long enough to swallow every doubling jump that lands past it
        val lost = ((300..420) + (426..700)).map { "n$it" }.toSet()
        for (indexDamaged in listOf(false, true)) {
            val restored = BackupKit(tmp.newFolder("dst-$indexDamaged"))
            val database = DamagedDatabase(source.backupDatabase, mapOf("messages" to lost), indexDamaged = indexDamaged)

            val (bytes, summary) = backup(database)
            restored.importer().restore(ByteArrayInputStream(bytes), BackupKit.passphrase()) {}

            assertTrue(summary.incomplete)
            assertEquals("index damaged: $indexDamaged", source.dump("messages").filter { it["id"] !in lost }, restored.dump("messages"))
            restored.close()
        }
    }

    @Test
    fun `every table that may be lost has the index its rows are found by`() = runTest {
        for (table in ExportScope.TABLES.filter { it.mayBeLost }) {
            source.backupDatabase.transaction { query("SELECT rowid FROM ${table.name} INDEXED BY sqlite_autoindex_${table.name}_1") { it.next() } }
        }
    }

    @Test
    fun `damage elsewhere, a transfer and a refusal of the lock fail the export as before`() = runTest {
        val messages = mapOf("messages" to setOf("n5"))
        val everyMessage = source.dump("messages").map { it["id"] as String }.toSet()
        val cases = mapOf(
            "a damaged contact" to (DamagedDatabase(source.backupDatabase, mapOf("contacts" to setOf("contact-bob"))) to BackupKit.passphrase()),
            "not one message left" to (DamagedDatabase(source.backupDatabase, mapOf("messages" to everyMessage)) to BackupKit.passphrase()),
            "a transfer" to (DamagedDatabase(source.backupDatabase, messages) to BackupKeySource.Session(ByteArray(32) { 1 })),
            "the lock" to (DamagedDatabase(source.backupDatabase, messages) { KeyGateClosedException(KeyGate.Site.DATABASE_PASSPHRASE) } to BackupKit.passphrase()),
        )
        for ((name, case) in cases) {
            val failed = runCatching { backup(case.first, case.second) }.exceptionOrNull()
            assertTrue(name, failed != null)
        }
        assertFalse(backup(source.backupDatabase).second.incomplete)
    }
}

/**
 * The database with the rows of [lost], by table and id, on damaged pages (and, with [indexDamaged], the indexes over them): a query that reads one fails as one over
 * SQLCipher does, and so does a count of its table or a subquery over it. The first [takenByAnother] reads fail as
 * those of a connection another query's damage took.
 */
private class DamagedDatabase(
    private val real: BackupDatabase,
    private val lost: Map<String, Set<String>>,
    private var takenByAnother: Int = 0,
    private val indexDamaged: Boolean = false,
    private val failure: () -> Exception = { ChatsDamagedException(IllegalStateException("page")) },
) : BackupDatabase {
    override suspend fun <T> transaction(block: suspend RawSql.() -> T): T = real.transaction { Damaged(this).block() }

    override suspend fun clearAllTables() = real.clearAllTables()

    private inner class Damaged(private val sql: RawSql) : RawSql {
        override suspend fun <T> query(sql: String, args: List<Any?>, read: (RawCursor) -> T): T {
            if (lost.keys.any { "SELECT id FROM $it WHERE" in sql || "SELECT COUNT(*) FROM $it" in sql }) throw failure()
            // An index has pages of its own: a read of it meets none of the table's
            if ("INDEXED BY" in sql && "NOT INDEXED" !in sql) {
                if (indexDamaged) throw failure()
                return this.sql.query(sql, args, read)
            }
            val table = lost.keys.firstOrNull { Regex("FROM $it\\b").containsMatchIn(sql) }
            if (table != null && takenByAnother > 0) {
                takenByAnother--
                throw ChatsDamagedException(IllegalStateException("closed"), elsewhere = true)
            }
            return this.sql.query(sql, args) { cursor -> read(if (table == null) cursor else Rows(cursor, lost.getValue(table))) }
        }

        override suspend fun execute(sql: String, args: List<Any?>) = this.sql.execute(sql, args)
    }

    private inner class Rows(private val cursor: RawCursor, private val lost: Set<String>) : RawCursor by cursor {
        override fun next(): Boolean {
            if (!cursor.next()) return false
            val id = (0 until cursor.columnCount).first { cursor.columnName(it) == "id" }
            if (cursor.text(id) in lost) throw failure()
            return true
        }
    }
}
