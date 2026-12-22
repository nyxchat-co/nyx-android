package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.data.local.database.AppDatabase
import com.nyx.nyxchat.data.local.openDesktopDatabase
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.UnwrappedKeys
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DesktopBackupDatabaseTest {
    private lateinit var dir: File
    private lateinit var db: AppDatabase
    private lateinit var backup: DesktopBackupDatabase
    private val gate = KeyGate()

    @BeforeTest
    fun setUp() {
        dir = Files.createTempDirectory("nyx-backup-db").toFile()
        gate.load(UnwrappedKeys(ByteArray(32) { (it + 1).toByte() }, ByteArray(32) { (it + 100).toByte() }))
        gate.open()
        val passphrase = gate.dbPassphrase()
        db = openDesktopDatabase(File(dir, "nyx_encrypted.db"), passphrase)
        passphrase.fill(0)
        backup = DesktopBackupDatabase(db)
    }

    @AfterTest
    fun tearDown() {
        db.close()
        gate.close()
        dir.deleteRecursively()
    }

    private suspend fun RawSql.insertContact(id: String, did: String) = execute("INSERT INTO contacts (id, display_name, did) VALUES (?, ?, ?)", listOf(id, "Bob", did))

    @Test
    fun rowsReadBackWithTheirColumnsAndTypes() = runBlocking {
        backup.transaction {
            insertContact("c1", "did:peer:bob")
            execute("INSERT INTO account_avatar (id, jpeg) VALUES (?, ?)", listOf(0L, byteArrayOf(1, 2, -1)))
        }

        backup.transaction {
            val columns = query("SELECT * FROM contacts") { cursor ->
                cursor.next()
                (0 until cursor.columnCount).map { cursor.columnName(it) to if (cursor.isNull(it)) null else cursor.text(it) }
            }
            assertEquals(listOf("id" to "c1", "display_name" to "Bob", "did" to "did:peer:bob", "nickname" to null), columns)
            val avatar = query("SELECT jpeg FROM account_avatar") { it.next(); it.blob(0) }
            assertContentEquals(byteArrayOf(1, 2, -1), avatar)
        }
    }

    @Test
    fun aRefusedRowIsAConstraintFailureAndTheTransactionRollsBack() = runBlocking {
        backup.transaction { insertContact("c1", "did:peer:bob") }

        assertFailsWith<SqlConstraintException> {
            backup.transaction {
                insertContact("c2", "did:peer:carol")
                insertContact("c3", "did:peer:bob")
            }
        }

        assertEquals(1L, backup.transaction { query("SELECT COUNT(*) FROM contacts") { it.next(); it.long(0) } })
    }

    @Test
    fun theSchemaVersionIsTheOneRoomWrote() = runBlocking {
        assertTrue(backup.transaction { schemaVersion() } > 0)
    }

    @Test
    fun clearAllTablesEmptiesEveryTableAndKeepsTheSchema() = runBlocking {
        backup.transaction {
            insertContact("c1", "did:peer:bob")
            execute("INSERT INTO account_avatar (id, jpeg) VALUES (?, ?)", listOf(0L, byteArrayOf(1)))
        }

        backup.clearAllTables()

        assertEquals(0L, backup.transaction { query("SELECT COUNT(*) FROM contacts") { it.next(); it.long(0) } })
        assertEquals(0L, backup.transaction { query("SELECT COUNT(*) FROM account_avatar") { it.next(); it.long(0) } })
        backup.transaction { insertContact("c9", "did:peer:bob") }
    }
}
