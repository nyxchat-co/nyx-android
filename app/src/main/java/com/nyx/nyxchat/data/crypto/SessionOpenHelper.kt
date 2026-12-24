package com.nyx.nyxchat.data.crypto

import android.annotation.SuppressLint
import android.database.Cursor
import android.database.CursorWrapper
import android.database.sqlite.SQLiteTransactionListener
import android.os.CancellationSignal
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.SupportSQLiteOpenHelper.Callback
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.sqlite.db.SupportSQLiteStatement
import com.nyx.nyxchat.data.local.database.AppDatabase
import com.nyx.nyxchat.data.local.database.MIGRATIONS
import com.nyx.nyxchat.domain.auth.ChatsUnreadableException
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * A [SupportSQLiteOpenHelper] that holds the SQLCipher key only while a session is open.
 *
 * Room's stock `SupportOpenHelperFactory` keeps the key for the life of the process, which leaves
 * the database key in memory behind the lock. This helper makes the SQLCipher delegate on first
 * use from the [KeyGate]'s key, which refuses while the gate is closed, and [closeForLock] closes
 * the delegate, zeroes the key it was made with and drops both, without closing the Room database.
 * It is the way Room's own `AutoClosingRoomOpenHelper` closes below Room.
 *
 * The key reaches SQLCipher in its raw form, `x'<64 hex digits>'` ([rawKeySpec]), not as a
 * passphrase. A passphrase makes SQLCipher run PBKDF2-HMAC-SHA512 over it on every connection
 * open, which holds a JNI critical lock for tens of milliseconds; the key is already 256 random
 * bits, so the derivation adds no security.
 *
 * The delegate is made with its own 67-byte key spec, which this helper zeroes after the delegate
 * is closed (the SQLCipher factory has no option to clear it itself).
 */
internal class SessionOpenHelper(
    private val configuration: SupportSQLiteOpenHelper.Configuration,
    private val keyGate: KeyGate,
    private val delegateFactory: (ByteArray) -> SupportSQLiteOpenHelper.Factory = { SupportOpenHelperFactory(it) },
) : SupportSQLiteOpenHelper {
    private val lock = Any()
    private var delegate: SupportSQLiteOpenHelper? = null
    private var passphrase: ByteArray? = null
    private var writeAheadLogging: Boolean? = null
    private var counted: CountingDatabase? = null
    private val openTransactions = AtomicInteger()

    override val databaseName: String? get() = configuration.name

    override val writableDatabase: SupportSQLiteDatabase
        get() = synchronized(lock) { counting(openDelegate().writableDatabase) }

    override val readableDatabase: SupportSQLiteDatabase
        get() = synchronized(lock) { counting(openDelegate().readableDatabase) }

    /** Transactions begun on the database and not yet ended, on any thread. */
    val activeTransactions: Int get() = openTransactions.get()

    /** The same wrapper for the same database, so Room's cached object stays one. Under [lock]. */
    private fun counting(database: SupportSQLiteDatabase): SupportSQLiteDatabase {
        counted?.takeIf { it.delegate === database }?.let { return it }
        return CountingDatabase(database, openTransactions, keyGate).also { counted = it }
    }

    override fun setWriteAheadLoggingEnabled(enabled: Boolean) {
        synchronized(lock) {
            writeAheadLogging = enabled
            delegate?.setWriteAheadLoggingEnabled(enabled)
        }
    }

    /** Whether the delegate, and with it the passphrase, is held. */
    val isOpen: Boolean get() = synchronized(lock) { delegate != null }

    /** Drops the delegate and zeroes the passphrase; the next access opens them again. Idempotent. */
    fun closeForLock() {
        synchronized(lock) {
            val held = delegate
            val key = passphrase
            delegate = null
            passphrase = null
            counted = null
            openTransactions.set(0)
            try {
                held?.close()
            } finally {
                key?.fill(0)
            }
        }
    }

    override fun close() = closeForLock()

    /** Called under [lock]. */
    private fun openDelegate(): SupportSQLiteOpenHelper {
        delegate?.let { return it }
        val key = rawKeySpec(keyGate.dbPassphrase())
        try {
            val made = delegateFactory(key).create(configuration)
            writeAheadLogging?.let { made.setWriteAheadLoggingEnabled(it) }
            passphrase = key
            delegate = made
            return made
        } catch (e: Throwable) {
            key.fill(0)
            throw e
        }
    }
}

/**
 * The database as the SQLCipher helper made it, with a count of the transactions begun and not yet
 * ended. The lock waits for the count to reach zero: closing the database under a transaction
 * leaves Room, whose refresh of its invalidation tables is one, ending it on a closed database.
 *
 * A plain query is not waited for. One the lock closes the database under fails with the
 * [IllegalStateException] of a closed connection pool, which reads as a defect; here it becomes the
 * gate's refusal ([refusedByLock]), as the query after it gets.
 */
private class CountingDatabase(
    val delegate: SupportSQLiteDatabase,
    private val open: AtomicInteger,
    private val keyGate: KeyGate,
) : SupportSQLiteDatabase by delegate {
    override fun query(query: String): Cursor = refusedByLock { RefusingCursor(delegate.query(query)) }

    override fun query(query: String, bindArgs: Array<out Any?>): Cursor = refusedByLock { RefusingCursor(delegate.query(query, bindArgs)) }

    override fun query(query: SupportSQLiteQuery): Cursor = refusedByLock { RefusingCursor(delegate.query(query)) }

    override fun query(query: SupportSQLiteQuery, cancellationSignal: CancellationSignal?): Cursor = refusedByLock { RefusingCursor(delegate.query(query, cancellationSignal)) }

    override fun compileStatement(sql: String): SupportSQLiteStatement = refusedByLock { RefusingStatement(delegate.compileStatement(sql)) }

    override fun execSQL(sql: String) = refusedByLock { delegate.execSQL(sql) }

    override fun execSQL(sql: String, bindArgs: Array<out Any?>) = refusedByLock { delegate.execSQL(sql, bindArgs) }

    override fun beginTransaction() = counted { delegate.beginTransaction() }

    override fun beginTransactionNonExclusive() = counted { delegate.beginTransactionNonExclusive() }

    override fun beginTransactionReadOnly() = counted { delegate.beginTransactionReadOnly() }

    override fun beginTransactionWithListener(transactionListener: SQLiteTransactionListener) = counted { delegate.beginTransactionWithListener(transactionListener) }

    override fun beginTransactionWithListenerNonExclusive(transactionListener: SQLiteTransactionListener) = counted { delegate.beginTransactionWithListenerNonExclusive(transactionListener) }

    override fun beginTransactionWithListenerReadOnly(transactionListener: SQLiteTransactionListener) = counted { delegate.beginTransactionWithListenerReadOnly(transactionListener) }

    override fun endTransaction() {
        try {
            refusedByLock { delegate.endTransaction() }
        } finally {
            open.updateAndGet { if (it > 0) it - 1 else 0 }
        }
    }

    /** Counts only a transaction that began. */
    private inline fun counted(begin: () -> Unit) {
        refusedByLock(begin)
        open.incrementAndGet()
    }

    /** Runs [call]; its failure is the lock's doing only when the database is closed and so is the gate. */
    private inline fun <T> refusedByLock(call: () -> T): T = try {
        call()
    } catch (e: IllegalStateException) {
        if (delegate.isOpen || keyGate.isOpen) throw e
        throw KeyGateClosedException(KeyGate.Site.DATABASE_PASSPHRASE).apply { initCause(e) }
    }

    /** SQLite runs a query as its cursor first moves, and again for each further window of rows. */
    private inner class RefusingCursor(cursor: Cursor) : CursorWrapper(cursor) {
        override fun getCount(): Int = refusedByLock { super.getCount() }

        override fun moveToFirst(): Boolean = refusedByLock { super.moveToFirst() }

        override fun moveToNext(): Boolean = refusedByLock { super.moveToNext() }

        override fun moveToPosition(position: Int): Boolean = refusedByLock { super.moveToPosition(position) }
    }

    private inner class RefusingStatement(private val statement: SupportSQLiteStatement) : SupportSQLiteStatement by statement {
        override fun execute() = refusedByLock { statement.execute() }

        override fun executeUpdateDelete(): Int = refusedByLock { statement.executeUpdateDelete() }

        override fun executeInsert(): Long = refusedByLock { statement.executeInsert() }

        override fun simpleQueryForLong(): Long = refusedByLock { statement.simpleQueryForLong() }

        override fun simpleQueryForString(): String? = refusedByLock { statement.simpleQueryForString() }
    }
}

/**
 * Makes the [SessionOpenHelper] Room builds the database on, and is the [com.nyx.nyxchat.domain.auth.DatabaseLock]
 * that closes it at the lock. Depends on the [KeyGate] only, so the session can hold it before the
 * database exists.
 *
 * The database is built with Room's auto-close enabled ([DatabaseEncryptionHelper]), with a timeout
 * that never fires. Room then hands its connection pool a stable database object that checks, on
 * every call, that the helper's database is open and asks the helper for a new one if it is not,
 * and it tells the invalidation tracker when a connection goes, so the tracker arms its triggers
 * again after the reopen. [closeForLock] is the close Room's timer would make, forced:
 * [attach] gives it the tracker's reset.
 */
@Singleton
class SessionOpenHelperFactory internal constructor(
    private val keyGate: KeyGate,
    private val built: Provider<AppDatabase>? = null,
    private val migrations: RoomDatabase.MigrationContainer = RoomDatabase.MigrationContainer().apply { addMigrations(*MIGRATIONS) },
    private val delegateFactory: (ByteArray) -> SupportSQLiteOpenHelper.Factory = { SupportOpenHelperFactory(it) },
) : SupportSQLiteOpenHelper.Factory,
    com.nyx.nyxchat.domain.auth.DatabaseLock {
    @Inject
    constructor(keyGate: KeyGate, database: Provider<AppDatabase>) : this(keyGate, built = database)

    private val lock = Any()
    private var helper: SessionOpenHelper? = null
    private var room: RoomAutoCloseAccess.Handle? = null
    private var database: RoomDatabase? = null

    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper = synchronized(lock) {
        // The previous helper is closed, so its passphrase copy does not outlive the replacement
        helper?.closeForLock()
        SessionOpenHelper(configuration.refusingUnreadable(migrations), keyGate, delegateFactory).also { helper = it }
    }

    override suspend fun openForSession() {
        val database = built ?: return
        withContext(Dispatchers.IO) { database.get().openHelper.writableDatabase }
    }

    /**
     * Gives the lock what it needs from Room: the built database, whose open helper holds the
     * invalidation tracker's reset and whose tracker the lock settles before it closes. Called
     * once, with the database Room built on this factory.
     */
    fun attach(database: RoomDatabase) {
        synchronized(lock) {
            room = RoomAutoCloseAccess.of(database.openHelper)
            this.database = database
        }
    }

    // refreshVersionsSync is public in Room but restricted to its library group by annotation; it is
    // the call that runs a pending refresh to its end
    @SuppressLint("RestrictedApi")
    override suspend fun closeForLock() {
        // Room's refresh of its invalidation tables may be mid-way, and a close under it leaves its
        // bookkeeping of that refresh undone, so the Flows never fire again. Settle it first, as
        // Room does before it closes an idle database: the refresh runs to its end here. A failure
        // (the database is already closed, or locked) is not a reason to keep the passphrase.
        val tracker = synchronized(lock) { database?.invalidationTracker }
        if (tracker != null) {
            withContext(Dispatchers.IO) {
                try {
                    tracker.refreshVersionsSync()
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                }
            }
        }
        // Then the transactions that are open end, for a bounded time: a refresh of Room's tables
        // is one, and ends on the database it began on
        val settling = synchronized(lock) { helper }
        if (settling != null) {
            withTimeoutOrNull(TRANSACTIONS_MAX_WAIT_MS) {
                while (settling.activeTransactions > 0) delay(TRANSACTIONS_POLL_MS)
            }
        }
        synchronized(lock) {
            helper?.closeForLock()
            // After the close: Room's cached database object finds it closed on its next call, and
            // the tracker forgets the triggers that died with the connection
            room?.resetTracker()
        }
    }

    private companion object {
        const val TRANSACTIONS_MAX_WAIT_MS = 2_000L
        const val TRANSACTIONS_POLL_MS = 5L
    }
}

/**
 * Room's callback, with its refusal of a file of another version, which no step of [migrations]
 * leads from, told apart from a step that failed and from a schema that is not its version's.
 */
private class RefusingCallback(private val room: Callback, private val migrations: RoomDatabase.MigrationContainer) : Callback(room.version) {
    override fun onConfigure(db: SupportSQLiteDatabase) = room.onConfigure(db)

    override fun onCreate(db: SupportSQLiteDatabase) = room.onCreate(db)

    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = refusing(oldVersion, newVersion) { room.onUpgrade(db, oldVersion, newVersion) }

    override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = refusing(oldVersion, newVersion) { room.onDowngrade(db, oldVersion, newVersion) }

    override fun onOpen(db: SupportSQLiteDatabase) = room.onOpen(db)

    override fun onCorruption(db: SupportSQLiteDatabase) = room.onCorruption(db)

    private inline fun refusing(oldVersion: Int, newVersion: Int, step: () -> Unit) = try {
        step()
    } catch (e: IllegalStateException) {
        throw if (migrations.findMigrationPath(oldVersion, newVersion) == null) ChatsUnreadableException(e) else e
    }
}

private fun SupportSQLiteOpenHelper.Configuration.refusingUnreadable(migrations: RoomDatabase.MigrationContainer) =
    SupportSQLiteOpenHelper.Configuration(context, name, RefusingCallback(callback, migrations), useNoBackupDirectory, allowDataLossOnRecovery)

private const val RAW_KEY_BYTES = 32
private const val HEX_DIGITS = "0123456789abcdef"

/**
 * SQLCipher's raw-key form of [key], the ASCII bytes of `x'<64 lowercase hex digits>'`, which
 * skips the key derivation. Built byte by byte so no `String` copy of the key exists. Zeroes [key]
 * before it returns; the caller passes a copy it owns.
 */
internal fun rawKeySpec(key: ByteArray): ByteArray {
    try {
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
    } finally {
        key.fill(0)
    }
}
