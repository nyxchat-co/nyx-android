package com.nyx.nyxchat.data.crypto

import android.annotation.SuppressLint
import android.content.Context
import android.database.Cursor
import android.database.CursorWrapper
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteReadOnlyDatabaseException
import android.database.sqlite.SQLiteTransactionListener
import android.os.CancellationSignal
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.SupportSQLiteOpenHelper.Callback
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.sqlite.db.SupportSQLiteStatement
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.database.AppDatabase
import com.nyx.nyxchat.data.local.database.MIGRATIONS
import com.nyx.nyxchat.domain.auth.ChatsDamagedException
import com.nyx.nyxchat.domain.auth.ChatsUnreadableException
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import com.nyx.nyxchat.domain.auth.chatsDamage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.zetetic.database.sqlcipher.SQLiteNotADatabaseException
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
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
 *
 * A damaged file is never deleted: SQLCipher's own handler of a corrupt database deletes nothing in
 * a build with encryption (`DefaultDatabaseErrorHandler`, checked in 4.21.0; the device test holds
 * a new version to it), and [RefusingCallback] does not pass Room's deletion on. The failure is a
 * [ChatsDamagedException] in the causes of SQLite's own exception, whose type Room's invalidation
 * work catches. [onDamaged] is told of one that a query of the open database meets.
 *
 * SQLCipher gives the whole connection up over one damaged page, so the next call after that gets a
 * new one, which reads what is intact, and [onReplaced] hears that the old one is gone. A
 * transaction that is open on the old one ends first.
 */
internal class SessionOpenHelper(
    private val configuration: SupportSQLiteOpenHelper.Configuration,
    private val keyGate: KeyGate,
    private val onDamaged: () -> Unit = {},
    private val onReplaced: () -> Unit = {},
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
        get() = synchronized(lock) {
            dropDamaged()
            counting(opening { openDelegate().writableDatabase })
        }

    override val readableDatabase: SupportSQLiteDatabase
        get() = synchronized(lock) {
            dropDamaged()
            counting(opening { openDelegate().readableDatabase })
        }

    private inline fun opening(open: () -> SupportSQLiteDatabase): SupportSQLiteDatabase = try {
        open()
    } catch (e: SQLiteException) {
        throw if (e.isDamage()) damagedDatabase(e) else e
    }

    /** Called under [lock]. */
    private fun dropDamaged() {
        if (counted?.retire() != true) return
        closeForLock()
        onReplaced()
    }

    /** Transactions begun on the database and not yet ended, on any thread. */
    val activeTransactions: Int get() = openTransactions.get()

    /** The same wrapper for the same database, so Room's cached object stays one. Under [lock]. */
    private fun counting(database: SupportSQLiteDatabase): SupportSQLiteDatabase {
        counted?.takeIf { it.delegate === database }?.let { return it }
        return CountingDatabase(database, openTransactions, keyGate, onDamaged).also { counted = it }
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
 * gate's refusal ([refusing]), as the query after it gets.
 *
 * A query that meets a damaged page takes the connection with it: SQLCipher refuses every read as
 * corrupt and every write as read-only from then on. Both fail as damage, and [onDamaged] hears of the
 * first. The database then reads as closed, which makes Room ask the helper for another, unless a
 * transaction is open on it: its statements and its end belong to this connection.
 */
private class CountingDatabase(
    val delegate: SupportSQLiteDatabase,
    private val open: AtomicInteger,
    private val keyGate: KeyGate,
    private val onDamaged: () -> Unit,
) : SupportSQLiteDatabase by delegate {
    @Volatile
    private var damaged = false
    private var retired = false

    override val isOpen: Boolean get() = delegate.isOpen && !(damaged && open.get() == 0)

    /** Gives a damaged connection up unless a transaction is open on it; one that comes to begin here after that is refused. */
    fun retire(): Boolean = synchronized(this) { (damaged && open.get() == 0).also { retired = it } }

    override fun query(query: String): Cursor = refusing { RefusingCursor(delegate.query(query)) }

    override fun query(query: String, bindArgs: Array<out Any?>): Cursor = refusing { RefusingCursor(delegate.query(query, bindArgs)) }

    override fun query(query: SupportSQLiteQuery): Cursor = refusing { RefusingCursor(delegate.query(query)) }

    override fun query(query: SupportSQLiteQuery, cancellationSignal: CancellationSignal?): Cursor = refusing { RefusingCursor(delegate.query(query, cancellationSignal)) }

    override fun compileStatement(sql: String): SupportSQLiteStatement = refusing { RefusingStatement(delegate.compileStatement(sql)) }

    override fun execSQL(sql: String) = refusing { delegate.execSQL(sql) }

    override fun execSQL(sql: String, bindArgs: Array<out Any?>) = refusing { delegate.execSQL(sql, bindArgs) }

    override fun beginTransaction() = counted { delegate.beginTransaction() }

    override fun beginTransactionNonExclusive() = counted { delegate.beginTransactionNonExclusive() }

    override fun beginTransactionReadOnly() = counted { delegate.beginTransactionReadOnly() }

    override fun beginTransactionWithListener(transactionListener: SQLiteTransactionListener) = counted { delegate.beginTransactionWithListener(transactionListener) }

    override fun beginTransactionWithListenerNonExclusive(transactionListener: SQLiteTransactionListener) = counted { delegate.beginTransactionWithListenerNonExclusive(transactionListener) }

    override fun beginTransactionWithListenerReadOnly(transactionListener: SQLiteTransactionListener) = counted { delegate.beginTransactionWithListenerReadOnly(transactionListener) }

    /** Room asks it before each query of a Flow and each refresh of its own. */
    override fun inTransaction(): Boolean = refusing { delegate.inTransaction() }

    override fun setTransactionSuccessful() = refusing { delegate.setTransactionSuccessful() }

    override fun endTransaction() {
        try {
            refusing { delegate.endTransaction() }
        } finally {
            ended()
        }
    }

    /** Counts the transaction before it begins, so the connection is not given up under it. */
    private inline fun counted(begin: () -> Unit) {
        synchronized(this) {
            if (retired) throw damagedDatabase(IllegalStateException("The damaged connection was replaced"), elsewhere = true)
            open.incrementAndGet()
        }
        try {
            refusing(begin)
        } catch (e: Throwable) {
            ended()
            throw e
        }
    }

    private fun ended() {
        open.updateAndGet { if (it > 0) it - 1 else 0 }
    }

    /** Runs [call]; a failure of a closed database is the lock's doing only when the gate is closed too. */
    private inline fun <T> refusing(call: () -> T): T = try {
        call()
    } catch (e: IllegalStateException) {
        if (delegate.isOpen) throw e
        // Closed for the connection that replaced this one
        if (damaged) throw damagedDatabase(e, elsewhere = true)
        if (keyGate.isOpen) throw e
        throw KeyGateClosedException(KeyGate.Site.DATABASE_PASSPHRASE).apply { initCause(e) }
    } catch (e: SQLiteException) {
        if (!e.isDamage() && !(damaged && e is SQLiteReadOnlyDatabaseException)) throw e
        val elsewhere = damaged
        damaged = true
        if (!elsewhere) onDamaged()
        throw damagedDatabase(e, elsewhere)
    }

    /** SQLite runs a query as its cursor first moves, and again for each further window of rows. */
    private inner class RefusingCursor(cursor: Cursor) : CursorWrapper(cursor) {
        override fun getCount(): Int = refusing { super.getCount() }

        override fun moveToFirst(): Boolean = refusing { super.moveToFirst() }

        override fun moveToNext(): Boolean = refusing { super.moveToNext() }

        override fun moveToPosition(position: Int): Boolean = refusing { super.moveToPosition(position) }
    }

    private inner class RefusingStatement(private val statement: SupportSQLiteStatement) : SupportSQLiteStatement by statement {
        override fun execute() = refusing { statement.execute() }

        override fun executeUpdateDelete(): Int = refusing { statement.executeUpdateDelete() }

        override fun executeInsert(): Long = refusing { statement.executeInsert() }

        override fun simpleQueryForLong(): Long = refusing { statement.simpleQueryForLong() }

        override fun simpleQueryForString(): String? = refusing { statement.simpleQueryForString() }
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
    private val file: () -> File? = { null },
    private val delegateFactory: (ByteArray) -> SupportSQLiteOpenHelper.Factory = { SupportOpenHelperFactory(it) },
) : SupportSQLiteOpenHelper.Factory,
    com.nyx.nyxchat.domain.auth.DatabaseLock {
    @Inject
    constructor(keyGate: KeyGate, database: Provider<AppDatabase>, @ApplicationContext context: Context) :
        this(keyGate, built = database, file = { context.getDatabasePath(AppConstants.Database.ROOM_FILE) })

    private val lock = Any()
    private var helper: SessionOpenHelper? = null

    /** Read without [lock] when a connection is replaced, which runs under Room's own lock. */
    @Volatile
    private var room: RoomAutoCloseAccess.Handle? = null
    private var database: RoomDatabase? = null

    /** What the open session wants to hear once, and nobody before it is open or after it closes. */
    private val onDamaged = AtomicReference<(() -> Unit)?>()

    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper = synchronized(lock) {
        // The previous helper is closed, so its passphrase copy does not outlive the replacement
        helper?.closeForLock()
        SessionOpenHelper(configuration.refusingUnreadable(migrations), keyGate, { onDamaged.getAndSet(null)?.invoke() }, { room?.resetTracker() }, delegateFactory).also { helper = it }
    }

    override suspend fun requireFile() {
        // Asked by its path: the gate is closed yet, and the database cannot be built before it opens
        if (withContext(Dispatchers.IO) { file()?.length() } == 0L) throw ChatsDamagedException(FileNotFoundException("The database file is missing or empty"))
    }

    override suspend fun openForSession(onDamaged: () -> Unit) {
        val database = built ?: return
        try {
            withContext(Dispatchers.IO) { database.get().openHelper.writableDatabase }
        } catch (e: SQLiteException) {
            throw e.chatsDamage() ?: e
        }
        this.onDamaged.set(onDamaged)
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
        onDamaged.set(null)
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

    // Room's own deletes the file
    override fun onCorruption(db: SupportSQLiteDatabase) = Unit

    private inline fun refusing(oldVersion: Int, newVersion: Int, step: () -> Unit) = try {
        step()
    } catch (e: IllegalStateException) {
        throw if (migrations.findMigrationPath(oldVersion, newVersion) == null) ChatsUnreadableException(e) else e
    }
}

private fun SupportSQLiteOpenHelper.Configuration.refusingUnreadable(migrations: RoomDatabase.MigrationContainer) = SupportSQLiteOpenHelper.Configuration(context, name, RefusingCallback(callback, migrations), useNoBackupDirectory, allowDataLossOnRecovery)

/** A page that fails its check or a file cut short; SQLCipher calls a damaged first page "not a database", as it would a wrong key, which the vault rules out. */
private fun SQLiteException.isDamage() = this is SQLiteDatabaseCorruptException || this is SQLiteNotADatabaseException

private fun damagedDatabase(cause: Exception, elsewhere: Boolean = false) = SQLiteDatabaseCorruptException(cause.message).apply { initCause(ChatsDamagedException(cause, elsewhere)) }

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
