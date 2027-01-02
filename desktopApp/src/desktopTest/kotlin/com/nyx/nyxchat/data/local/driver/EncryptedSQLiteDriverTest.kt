package com.nyx.nyxchat.data.local.driver

import androidx.room.Room
import androidx.room.immediateTransaction
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.execSQL
import com.nyx.nyxchat.utils.isBusyStore
import com.nyx.nyxchat.utils.isDiskFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import com.sun.management.HotSpotDiagnosticMXBean
import java.io.File
import java.lang.management.ManagementFactory
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.sql.Statement
import java.util.Properties
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EncryptedSQLiteDriverTest {
    private lateinit var dir: File
    private lateinit var file: File
    private val key = ByteArray(32) { (it * 7 + 1).toByte() }

    @BeforeTest
    fun setUp() {
        dir = Files.createTempDirectory("nyx-driver").toFile()
        file = File(dir, "test.db")
    }

    @AfterTest
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun driver(k: ByteArray = key) = EncryptedSQLiteDriver(k.copyOf())

    private fun createWithRows(): Unit =
        driver().open(file.path).use { c ->
            c.execSQL("CREATE TABLE t(id INTEGER PRIMARY KEY, v TEXT, b BLOB, r REAL, n INTEGER)")
            c.prepare("INSERT INTO t(v, b, r, n) VALUES (?, ?, ?, ?)").use { s ->
                s.bindText(1, "hello")
                s.bindBlob(2, byteArrayOf(1, 2, 3))
                s.bindDouble(3, 1.5)
                s.bindNull(4)
                s.step()
            }
        }

    @Test
    fun aLockedFileAndAFullOneAreReadByTheStoreRules() {
        createWithRows()
        driver().open(file.path).use { holder ->
            holder.execSQL("BEGIN IMMEDIATE")
            driver().open(file.path).use { other ->
                other.execSQL("PRAGMA busy_timeout = 0")
                val busy = assertFailsWith<SQLiteException> { other.execSQL("BEGIN IMMEDIATE") }
                assertTrue(busy.isBusyStore(), busy.message)
            }
            holder.execSQL("ROLLBACK")
            holder.execSQL("PRAGMA max_page_count = 1")
            val full = assertFailsWith<SQLiteException> { holder.execSQL("INSERT INTO t(v) VALUES (hex(zeroblob(100000)))") }
            assertTrue(full.isDiskFailure(), full.message)
        }
    }

    @Test
    fun valuesRoundTripWithTheirTypes() {
        createWithRows()
        driver().open(file.path).use { c ->
            c.prepare("SELECT v, b, r, n FROM t").use { s ->
                assertTrue(s.step())
                assertEquals("hello", s.getText(0))
                assertContentEquals(byteArrayOf(1, 2, 3), s.getBlob(1))
                assertEquals(1.5, s.getDouble(2))
                assertTrue(s.isNull(3))
                assertEquals(listOf(3, 4, 2, 5), (0..3).map { s.getColumnType(it) })
                assertEquals(listOf("v", "b", "r", "n"), (0..3).map { s.getColumnName(it) })
                assertEquals(false, s.step())
            }
        }
    }

    @Test
    fun columnMetadataIsAvailableBeforeStepAndOnEveryReuse() {
        createWithRows()
        driver().open(file.path).use { c ->
            c.prepare("SELECT v, b FROM t WHERE id = ?").use { s ->
                repeat(3) {
                    s.bindLong(1, 1)
                    assertEquals(2, s.getColumnCount())
                    assertEquals(listOf("v", "b"), (0..1).map { s.getColumnName(it) })
                    assertTrue(s.step())
                    assertEquals("hello", s.getText(0))
                    assertEquals(false, s.step())
                    s.reset()
                    assertEquals(listOf("v", "b"), (0..1).map { s.getColumnName(it) })
                }
            }
        }
    }

    @Test
    fun aMetadataCallDoesNotSkipOrRepeatRows() {
        createWithRows()
        driver().open(file.path).use { c ->
            c.prepare("INSERT INTO t(v) VALUES ('second')").use { it.step() }
            c.prepare("SELECT v FROM t ORDER BY id").use { s ->
                assertEquals(1, s.getColumnCount())
                assertTrue(s.step())
                assertEquals("hello", s.getText(0))
                assertTrue(s.step())
                assertEquals("second", s.getText(0))
                assertEquals(false, s.step())
            }
        }
    }

    @Test
    fun aMetadataCallDoesNotRunAWrite() {
        createWithRows()
        driver().open(file.path).use { c ->
            c.prepare("INSERT INTO t(v) VALUES ('more')").use { s ->
                assertEquals(0, s.getColumnCount())
                c.prepare("SELECT COUNT(*) FROM t").use { q ->
                    assertTrue(q.step())
                    assertEquals(1L, q.getLong(0))
                }
                assertEquals(false, s.step())
            }
            c.prepare("SELECT COUNT(*) FROM t").use { q ->
                assertTrue(q.step())
                assertEquals(2L, q.getLong(0))
            }
        }
    }

    @Test
    fun aWithThatEndsInAWriteRunsOnceAtTheMetadataCall() {
        createWithRows()
        driver().open(file.path).use { c ->
            c.prepare("WITH n(x) AS (SELECT 'with') INSERT INTO t(v) SELECT x FROM n").use { s ->
                assertEquals(0, s.getColumnCount())
                assertEquals(false, s.step())
            }
            c.prepare("SELECT COUNT(*) FROM t").use { q ->
                assertTrue(q.step())
                assertEquals(2L, q.getLong(0))
            }
        }
    }

    @Test
    fun aMetadataCallThatFailsInATransactionResyncsAndTheStatementRunsAgain() {
        createWithRows()
        driver().open(file.path).use { c ->
            c.execSQL("BEGIN")
            assertTrue(c.inTransaction())
            c.prepare("WITH n(x) AS (SELECT 1) INSERT OR ROLLBACK INTO t(id) SELECT x FROM n").use { s ->
                assertFailsWith<SQLiteException> { s.getColumnCount() }
                assertFalse(c.inTransaction())
                assertFailsWith<SQLiteException> { s.step() }
            }
        }
    }

    @Test
    fun anEmptyResultStillHasItsColumns() {
        createWithRows()
        driver().open(file.path).use { c ->
            c.prepare("SELECT v, n FROM t WHERE id = ?").use { s ->
                repeat(2) {
                    s.bindLong(1, 99)
                    assertEquals(2, s.getColumnCount())
                    assertEquals(false, s.step())
                    assertEquals(listOf("v", "n"), (0..1).map { s.getColumnName(it) })
                    s.reset()
                }
            }
        }
    }

    @Test
    fun aNameBasedDaoQueryWorksOnRepeatedCalls() =
        runBlocking {
            val driver = driver()
            val db =
                Room
                    .databaseBuilder<NoteDatabase>(name = file.path, factory = { NoteDatabase_Impl() })
                    .setDriver(driver)
                    .setQueryCoroutineContext(Dispatchers.IO)
                    .build()
            try {
                val id = db.notes().insert(Note(text = "one"))
                repeat(3) { assertEquals(Note(id, "one"), db.notes().get(id)) }
                assertEquals(null, db.notes().get(id + 1))
            } finally {
                db.close()
                driver.close()
            }
        }

    @Test
    fun wrongKeyFails() {
        createWithRows()
        val other = key.copyOf().also { it[0] = (it[0] + 1).toByte() }
        assertFailsWith<SQLiteException> { driver(other).open(file.path) }
    }

    @Test
    fun aFileKeyedThroughTheConnectionPropertyStillOpens() {
        val properties = Properties().apply {
            setProperty("cipher", "sqlcipher")
            setProperty("legacy", "4")
            setProperty("key", key.joinToString("", "x'", "'") { "%02x".format(it) })
        }
        DriverManager.getConnection("jdbc:sqlite:${file.path}", properties).use { c ->
            c.createStatement().use { it.execute("PRAGMA journal_mode = WAL") }
            c.createStatement().use { it.execute("CREATE TABLE t AS SELECT 'kept' AS v") }
        }
        driver().open(file.path).use { c ->
            c.prepare("SELECT v FROM t").use { s ->
                assertTrue(s.step())
                assertEquals("kept", s.getText(0))
            }
        }
    }

    /** Searches a dump of the live heap, so a copy held anywhere, by the JDBC library too, is found. */
    @Test
    fun anOpenConnectionLeavesNoKeyOnTheHeapOnceTheDriverIsClosed() {
        val driver = driver()
        driver.open(file.path).use { c ->
            c.execSQL("CREATE TABLE t(v)")
            assertTrue(keyIsOnTheHeap("before"), "the driver's own copy, which proves the search finds one")
            driver.close()
            assertFalse(keyIsOnTheHeap("after"))
            c.execSQL("INSERT INTO t VALUES (1)")
        }
    }

    private fun keyIsOnTheHeap(name: String): Boolean {
        val dump = File(dir, "$name.hprof")
        ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean::class.java).dumpHeap(dump.path, true)
        val hex = key.joinToString("") { "%02x".format(it) }.toByteArray(Charsets.US_ASCII)
        return FileChannel.open(dump.toPath()).use { channel ->
            val bytes = channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size())
            (0..bytes.limit() - hex.size).any { at -> hex.indices.all { bytes[at + it] == hex[it] } }
        }
    }

    @Test
    fun fileIsNotReadableWithoutKeyAndHasNoPlaintextHeader() {
        createWithRows()
        val head = file.readBytes().copyOf(16)
        assertTrue(!head.contentEquals("SQLite format 3\u0000".toByteArray()))
    }

    /** Re-reads page 1 with plain javax.crypto, following the SQLCipher 4 page format spec. */
    @Test
    fun fileIsStockSqlCipher4WithTheSameRawKey() {
        createWithRows()
        val page = file.readBytes().copyOf(4096)
        val salt = page.copyOfRange(0, 16)
        val reserve = 80
        val body = page.copyOfRange(16, 4096 - reserve)
        val iv = page.copyOfRange(4096 - reserve, 4096 - reserve + 16)
        val storedMac = page.copyOfRange(4096 - reserve + 16, 4096)

        val macSalt = ByteArray(16) { (salt[it].toInt() xor 0x3a).toByte() }
        // PBKDF2-HMAC-SHA512, 2 iterations, first 32 bytes: u1 xor u2.
        fun hmac(
            k: ByteArray,
            vararg data: ByteArray,
        ) = Mac.getInstance("HmacSHA512").run {
            init(SecretKeySpec(k, "HmacSHA512"))
            data.forEach { update(it) }
            doFinal()
        }
        val u1 = hmac(key, macSalt, byteArrayOf(0, 0, 0, 1))
        val u2 = hmac(key, u1)
        val macKey = ByteArray(32) { (u1[it].toInt() xor u2[it].toInt()).toByte() }
        val mac = Mac.getInstance("HmacSHA512").apply { init(SecretKeySpec(macKey, "HmacSHA512")) }
        mac.update(body)
        mac.update(iv)
        mac.update(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(1).array())
        assertContentEquals(storedMac, mac.doFinal(), "page 1 HMAC-SHA512 with the SQLCipher 4 derived MAC key")

        val plain =
            Cipher
                .getInstance("AES/CBC/NoPadding")
                .apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)) }
                .doFinal(body)
        // Plaintext starts at byte 16 of the page: page size (big-endian), file format versions.
        val pageSize = ((plain[0].toInt() and 0xff) shl 8) or (plain[1].toInt() and 0xff)
        assertEquals(4096, pageSize)
        assertEquals(80, plain[4].toInt() and 0xff, "reserved bytes per page")
    }

    @Test
    fun secureDeleteAndWalAreOn() {
        createWithRows()
        driver().open(file.path).use { c ->
            assertEquals(1L, pragma(c, "secure_delete"))
            assertEquals("wal", pragmaText(c, "journal_mode"))
        }
    }

    @Test
    fun roomWriterReaderRollbackAndFlow() =
        runBlocking {
            val driver = driver()
            val db =
                Room
                    .databaseBuilder<NoteDatabase>(name = file.path, factory = { NoteDatabase_Impl() })
                    .setDriver(driver)
                    .setQueryCoroutineContext(Dispatchers.IO)
                    .build()
            try {
                val dao = db.notes()
                val seen = Channel<List<String>>(Channel.UNLIMITED)
                val collector = launch { dao.observeTexts().collect { seen.send(it) } }
                assertEquals(emptyList(), next(seen))

                dao.insert(Note(text = "one"))
                assertEquals(listOf("one"), next(seen))
                assertEquals(1, dao.count())

                db.useWriterConnection { w ->
                    w.usePrepared("PRAGMA secure_delete") { s ->
                        s.step()
                        assertEquals(1L, s.getLong(0))
                    }
                    runCatching {
                        w.immediateTransaction {
                            usePrepared("INSERT INTO notes(text) VALUES ('ghost')") { it.step() }
                            error("abort")
                        }
                    }
                }
                db.useReaderConnection { r ->
                    r.usePrepared("SELECT COUNT(*) FROM notes WHERE text = 'ghost'") { s ->
                        s.step()
                        assertEquals(0L, s.getLong(0))
                    }
                    r.usePrepared("PRAGMA secure_delete") { s ->
                        s.step()
                        assertEquals(1L, s.getLong(0))
                    }
                }

                dao.insert(Note(text = "two"))
                assertEquals(listOf("one", "two"), next(seen))
                collector.cancel()
            } finally {
                db.close()
                driver.close()
            }
        }

    @Test
    fun aRollbackSqliteDoesOnItsOwnLeavesTheWriterUsable() =
        runBlocking {
            val driver = driver()
            val db =
                Room
                    .databaseBuilder<NoteDatabase>(name = file.path, factory = { NoteDatabase_Impl() })
                    .setDriver(driver)
                    .setQueryCoroutineContext(Dispatchers.IO)
                    .build()
            try {
                val dao = db.notes()
                dao.insert(Note(id = 1, text = "one"))
                db.useWriterConnection { w ->
                    assertFailsWith<SQLiteException> {
                        w.immediateTransaction {
                            usePrepared("INSERT OR ROLLBACK INTO notes(id, text) VALUES (1, 'dup')") { it.step() }
                        }
                    }
                }
                withTimeout(10_000) { dao.insert(Note(id = 2, text = "two")) }
                assertEquals(2, dao.count())
            } finally {
                db.close()
                driver.close()
            }
        }

    @Test
    fun aConnectionWithoutCipherSupportIsRefused() {
        val statement =
            Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Statement::class.java)) { _, method, _ ->
                if (method.name == "execute") throw SQLException("no such function: sqlite3mc_version")
                null
            } as Statement
        val plain =
            Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Connection::class.java)) { _, method, _ ->
                if (method.name == "createStatement") statement else null
            } as Connection
        assertFailsWith<SQLException> { requireCipherBuild(plain) }
    }

    private suspend fun next(channel: Channel<List<String>>) = withTimeout(10_000) { channel.receive() }

    private fun pragma(
        c: SQLiteConnection,
        name: String,
    ): Long = c.prepare("PRAGMA $name").use { s -> s.step(); s.getLong(0) }

    private fun pragmaText(
        c: SQLiteConnection,
        name: String,
    ): String = c.prepare("PRAGMA $name").use { s -> s.step(); s.getText(0) }
}
