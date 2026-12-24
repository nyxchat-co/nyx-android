package com.nyx.nyxchat.data.crypto

import android.content.Context
import androidx.room.ExperimentalRoomApi
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.nyx.nyxchat.data.local.database.MIGRATIONS
import com.nyx.nyxchat.domain.auth.KeyGate
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Reads the database key from the [KeyGate] and builds the encrypted Room database with it.
 *
 * [getDatabasePassphrase] is behind the gate, so building the database before a PIN or after the
 * session closes fails with its refusal instead of handing out the key. The database itself is
 * built on a [SessionOpenHelperFactory], whose helper holds the key only while a session is open.
 * The key is the random 32 bytes the key vault holds; SQLCipher gets it in raw-key form
 * (`x'<64 hex>'`, see [rawKeySpec]), not as a passphrase, so it runs no key derivation.
 */
@Singleton
open class DatabaseEncryptionHelper
@Inject
constructor(
    private val keyGate: KeyGate,
    private val sessionOpenHelperFactory: SessionOpenHelperFactory,
) {
    /**
     * A copy of the database passphrase; the caller zeroes it.
     *
     * @throws com.nyx.nyxchat.domain.auth.KeyGateClosedException when the key gate is closed
     */
    open fun getDatabasePassphrase(): ByteArray = keyGate.dbPassphrase()

    /**
     * Creates an encrypted Room database builder
     *
     * @throws com.nyx.nyxchat.domain.auth.KeyGateClosedException when the key gate is closed
     */
    @OptIn(ExperimentalRoomApi::class)
    open fun <T : RoomDatabase> createEncryptedDatabase(
        context: Context,
        klass: Class<T>,
        databaseName: String,
    ): RoomDatabase.Builder<T> {
        // Refuses here with the gate closed; the open helper reads the passphrase itself, on each
        // open, and drops it at the lock
        clearPassphrase(getDatabasePassphrase())

        return Room.databaseBuilder(context, klass, databaseName)
            .openHelperFactory(sessionOpenHelperFactory)
            .addMigrations(*MIGRATIONS)
            .addCallback(
                object : RoomDatabase.Callback() {
                    // A deleted row is overwritten with zeros, not left in its page until the next VACUUM
                    override fun onOpen(db: SupportSQLiteDatabase) {
                        db.query("PRAGMA secure_delete = ON").use { it.moveToFirst() }
                    }
                },
            )
            // Room's own auto-close, for the stable database object and the tracker's reset on
            // reopen; the timeout never fires, the lock is what closes it
            .setAutoCloseTimeout(AUTO_CLOSE_NEVER_DAYS, TimeUnit.DAYS)
    }

    /** Gives the lock the built database's open helper, which holds what it needs to re-arm Room's invalidation. */
    open fun attachToLock(database: RoomDatabase) {
        sessionOpenHelperFactory.attach(database)
    }

    /**
     * Securely wipes the passphrase from memory
     */
    open fun clearPassphrase(passphrase: ByteArray) {
        passphrase.fill(0)
    }

    private companion object {
        /** A year of idle: the timer exists only because Room's auto-close needs one. */
        const val AUTO_CLOSE_NEVER_DAYS = 365L
    }
}
