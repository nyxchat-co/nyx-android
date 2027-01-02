package com.nyx.nyxchat.data.local.driver

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteException
import androidx.sqlite.SQLiteStatement
import org.sqlite.core.DB
import org.sqlite.core.NativeDB
import org.sqlite.jdbc4.JDBC4Connection
import java.lang.reflect.InvocationTargetException
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Statement
import java.sql.Types
import java.util.Properties
import java.util.logging.Level
import java.util.logging.Logger

/**
 * Room's [SQLiteDriver] for the desktop JVM over SQLite3 Multiple Ciphers in its SQLCipher 4
 * mode, so a file written here has the same on-disk format as one written by `sqlcipher-android`:
 * page size 4096, AES-256-CBC, HMAC-SHA512, 80-byte page reserve.
 *
 * The key is the 32-byte raw key, applied as `x'<64 hex digits>'` exactly as
 * `SessionOpenHelper.rawKeySpec` does on Android, so no key derivation runs. Every connection is
 * checked against the key before it is handed out, so a wrong key fails in [open], not on the
 * first query. Each connection also gets `secure_delete = ON`, WAL and a busy timeout.
 *
 * Room builds its own reader and writer connections over [open] ([hasConnectionPool] is false).
 * [rawKey] is copied; [close] zeroes the copy.
 */
class EncryptedSQLiteDriver(
    rawKey: ByteArray,
) : SQLiteDriver,
    AutoCloseable {
    private val keySpec = rawKeySpec(rawKey)

    override val hasConnectionPool: Boolean get() = false

    override fun open(fileName: String): SQLiteConnection {
        check(keySpec.any { it != 0.toByte() }) { "The driver is closed" }
        val connection =
            try {
                openKeyed(fileName, keySpec)
            } catch (e: SQLException) {
                throw e.asSQLiteException()
            }
        try {
            requireCipherBuild(connection)
            connection.createStatement().use { statement ->
                // The first read of the file is what rejects a wrong key.
                statement.execute("SELECT count(*) FROM sqlite_master")
                statement.execute("PRAGMA secure_delete = ON")
                statement.execute("PRAGMA journal_mode = WAL")
                statement.execute("PRAGMA busy_timeout = $BUSY_TIMEOUT_MS")
            }
        } catch (e: SQLException) {
            runCatching { connection.close() }
            throw e.asSQLiteException()
        }
        return JdbcConnection(connection)
    }

    override fun close() = keySpec.fill(0)

    private companion object {
        const val BUSY_TIMEOUT_MS = 5_000

        // The library logs the SQL it runs at TRACE; with the key in a PRAGMA that would write it out.
        // The reference keeps java.util.logging from dropping the level.
        val sqliteLogger: Logger = Logger.getLogger("org.sqlite").apply { level = Level.OFF }
    }
}

/**
 * Opens [fileName] and applies [keySpec] as bytes that are zeroed afterwards. The `key` connection property takes a String, which
 * cannot be wiped and which the library keeps for as long as the connection lives.
 *
 * The library reads the file inside its constructor, so the key has to go in before the first statement it creates there.
 * SQLite's own copies are out of reach: the text of the PRAGMA in freed native memory, and the key the open connection works with.
 */
private fun openKeyed(
    fileName: String,
    keySpec: ByteArray,
): Connection {
    var keyed = false
    val connection =
        object : JDBC4Connection("jdbc:sqlite:$fileName", fileName, Properties()) {
            override fun createStatement(): Statement {
                if (!keyed) {
                    applyKey(database, keySpec)
                    keyed = true
                }
                return super.createStatement()
            }
        }
    if (!keyed) {
        connection.close()
        throw SQLException("The connection was opened without its key")
    }
    return connection
}

private fun applyKey(
    database: DB,
    keySpec: ByteArray,
) {
    // Without legacy=4 the library leaves header bytes 16..23 in the clear, which stock SQLCipher 4 cannot open.
    val prefix = "PRAGMA cipher='sqlcipher'; PRAGMA legacy=4; PRAGMA key=\"".toByteArray(Charsets.US_ASCII)
    val pragma = ByteArray(prefix.size + keySpec.size + 1)
    prefix.copyInto(pragma)
    keySpec.copyInto(pragma, prefix.size)
    pragma[pragma.lastIndex] = '"'.code.toByte()
    try {
        val result = execUtf8.invoke(database, pragma) as Int
        if (result != SQLITE_OK) throw SQLException("The key was refused with code $result")
    } catch (e: InvocationTargetException) {
        // Without its message or cause, which could quote the statement.
        throw e.targetException as? Error ?: SQLException("The key could not be applied")
    } finally {
        pragma.fill(0)
    }
}

/** The library's own entry for SQL as bytes; its public ones all take a String. */
private val execUtf8 = NativeDB::class.java.getDeclaredMethod("_exec_utf8", ByteArray::class.java).apply { isAccessible = true }

private const val SQLITE_OK = 0

/**
 * A plain SQLite build ignores the key and writes the file in the clear, so a connection
 * is only used when it runs the SQLite3 Multiple Ciphers build.
 */
internal fun requireCipherBuild(connection: Connection) {
    try {
        connection.createStatement().use { it.execute("SELECT sqlite3mc_version()") }
    } catch (e: SQLException) {
        throw SQLException("The SQLite build has no cipher support; refusing to open an unencrypted file", e)
    }
}

/**
 * JDBC does not expose `sqlite3_get_autocommit`, so [inTransaction] follows the BEGIN, COMMIT, END
 * and ROLLBACK statements that ran on this connection. Room starts and ends its transactions with
 * exactly those; savepoints are not tracked.
 *
 * SQLite also ends a transaction by itself (INSERT OR ROLLBACK, SQLITE_FULL, an I/O error). After a
 * failed statement inside a transaction the flag is checked against the engine with a BEGIN: it
 * is refused only while a transaction is open. Room's `markRecycled` rolls back whenever the flag
 * is set, and that ROLLBACK throws once SQLite has already rolled back.
 */
private class JdbcConnection(
    private val connection: Connection,
) : SQLiteConnection {
    @Volatile private var inTransaction = false

    override fun inTransaction(): Boolean = inTransaction

    override fun prepare(sql: String): SQLiteStatement =
        try {
            JdbcStatement(connection.prepareStatement(sql), transactionEffect(sql), mayReturnRows(sql), { inTransaction = it }, ::resyncTransaction)
        } catch (e: SQLException) {
            throw e.asSQLiteException()
        }

    private fun resyncTransaction() {
        if (!inTransaction) return
        inTransaction =
            try {
                connection.createStatement().use { it.execute("BEGIN") }
                connection.createStatement().use { it.execute("ROLLBACK") }
                false
            } catch (e: SQLException) {
                true
            }
    }

    override fun close() {
        try {
            connection.close()
        } catch (e: SQLException) {
            throw e.asSQLiteException()
        }
    }
}

private val rollbackToSavepoint = Regex("""^\s*ROLLBACK(\s+TRANSACTION)?\s+TO\b""", RegexOption.IGNORE_CASE)

private fun transactionEffect(sql: String): Boolean? {
    val word = sql.trimStart().takeWhile { it.isLetter() }.uppercase()
    return when {
        word == "BEGIN" -> true
        word == "COMMIT" || word == "END" -> false
        word == "ROLLBACK" -> if (rollbackToSavepoint.containsMatchIn(sql)) null else false
        else -> null
    }
}

private val rowReturningWords = setOf("SELECT", "WITH", "VALUES", "PRAGMA", "EXPLAIN")

private fun mayReturnRows(sql: String) = sql.trimStart().takeWhile { it.isLetter() }.uppercase() in rowReturningWords

private class JdbcStatement(
    private val statement: PreparedStatement,
    private val transactionEffect: Boolean?,
    private val mayReturnRows: Boolean,
    private val onTransactionChange: (Boolean) -> Unit,
    private val onFailure: () -> Unit,
) : SQLiteStatement {
    private var results: ResultSet? = null
    private var started = false
    private var closed = false

    // The JDBC metadata only exists once the statement has run, so the first column lookup of a
    // statement that may return rows (SELECT, WITH, VALUES, PRAGMA, EXPLAIN) runs it, and step()
    // continues on the same result. That includes a WITH that ends in an INSERT, UPDATE or DELETE:
    // it runs once, at the lookup instead of at step(). Every other statement runs at its first
    // step(). The columns of a prepared statement never change, so later lookups and reuses read
    // the cache.
    private val columns: List<String> by lazy {
        if (!mayReturnRows) return@lazy emptyList()
        start()
        results?.metaData?.let { meta -> List(meta.columnCount) { meta.getColumnLabel(it + 1) } } ?: emptyList()
    }

    override fun bindBlob(
        index: Int,
        value: ByteArray,
    ) = sql { statement.setBytes(index, value) }

    override fun bindDouble(
        index: Int,
        value: Double,
    ) = sql { statement.setDouble(index, value) }

    override fun bindLong(
        index: Int,
        value: Long,
    ) = sql { statement.setLong(index, value) }

    override fun bindText(
        index: Int,
        value: String,
    ) = sql { statement.setString(index, value) }

    override fun bindNull(index: Int) = sql { statement.setNull(index, Types.NULL) }

    override fun getBlob(index: Int): ByteArray = sql { current().getBytes(index + 1) ?: ByteArray(0) }

    override fun getDouble(index: Int): Double = sql { current().getDouble(index + 1) }

    override fun getLong(index: Int): Long = sql { current().getLong(index + 1) }

    override fun getText(index: Int): String = sql { current().getString(index + 1) ?: "" }

    override fun isNull(index: Int): Boolean = sql { current().getObject(index + 1) == null }

    override fun getColumnCount(): Int = sql { columns.size }

    override fun getColumnName(index: Int): String = sql { columns[index] }

    override fun getColumnType(index: Int): Int =
        sql {
            when (current().getObject(index + 1)) {
                null -> SQLITE_NULL
                is Byte, is Short, is Int, is Long -> SQLITE_INTEGER
                is Float, is Double -> SQLITE_FLOAT
                is ByteArray -> SQLITE_BLOB
                else -> SQLITE_TEXT
            }
        }

    override fun step(): Boolean =
        sql {
            start()
            results?.next() ?: false
        }

    override fun reset() =
        sql {
            results?.close()
            results = null
            started = false
        }

    override fun clearBindings() = sql { statement.clearParameters() }

    override fun close() {
        if (closed) return
        closed = true
        try {
            results?.close()
            statement.close()
        } catch (e: SQLException) {
            throw e.asSQLiteException()
        }
    }

    private fun current(): ResultSet = results ?: throw SQLiteException("No row: step() has not returned true")

    private fun start() {
        if (started) return
        started = true
        try {
            val hasRows = statement.execute()
            transactionEffect?.let(onTransactionChange)
            results = if (hasRows) statement.resultSet else null
        } catch (e: SQLException) {
            started = false
            onFailure()
            throw e
        }
    }

    private inline fun <T> sql(block: () -> T): T {
        check(!closed) { "The statement is closed" }
        try {
            return block()
        } catch (e: SQLException) {
            throw e.asSQLiteException()
        }
    }

    private companion object {
        const val SQLITE_INTEGER = 1
        const val SQLITE_FLOAT = 2
        const val SQLITE_TEXT = 3
        const val SQLITE_BLOB = 4
        const val SQLITE_NULL = 5
    }
}

/** With SQLite's code where the shared code reads it, as Android's driver writes it; the extended one where the library names it. */
private fun SQLException.asSQLiteException(): SQLiteException {
    val code = (this as? org.sqlite.SQLiteException)?.resultCode?.code?.takeIf { it > 0 } ?: errorCode
    return SQLiteException("${message ?: "SQLite error"} (code $code)")
}

private const val RAW_KEY_BYTES = 32
private const val HEX_DIGITS = "0123456789abcdef"

private fun rawKeySpec(key: ByteArray): ByteArray {
    require(key.size == RAW_KEY_BYTES) { "The database key is $RAW_KEY_BYTES bytes" }
    val spec = ByteArray(2 + RAW_KEY_BYTES * 2 + 1)
    spec[0] = 'x'.code.toByte()
    spec[1] = '\''.code.toByte()
    key.forEachIndexed { i, b ->
        val value = b.toInt() and 0xff
        spec[2 + i * 2] = HEX_DIGITS[value ushr 4].code.toByte()
        spec[3 + i * 2] = HEX_DIGITS[value and 0x0f].code.toByte()
    }
    spec[spec.lastIndex] = '\''.code.toByte()
    return spec
}
