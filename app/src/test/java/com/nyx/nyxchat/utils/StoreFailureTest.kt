package com.nyx.nyxchat.utils

import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import com.nyx.nyxchat.domain.auth.ChatsDamagedException
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import uniffi.navia_core.DidCommException
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class StoreFailureTest {

    @Test
    fun `a store that cannot read or write is told from a row or a message it refuses`() {
        val cases = listOf(
            SQLiteFullException("database or disk is full (code 13 SQLITE_FULL)") to true,
            SQLiteException("disk I/O error (code 1802 SQLITE_IOERR_FSTAT)") to true,
            SQLiteException("[SQLITE_FULL] Insertion failed because database is full (database or disk is full) (code 13)") to true,
            SQLiteDatabaseCorruptException("no code") to true,
            IllegalStateException(ChatsDamagedException(IllegalStateException())) to true,
            KeyGateClosedException(KeyGate.Site.DATABASE_PASSPHRASE) to true,
            SQLiteConstraintException("UNIQUE constraint failed (code 1555 SQLITE_CONSTRAINT_PRIMARYKEY)") to false,
            SQLiteException("no such column (code 1 SQLITE_ERROR)") to false,
            IllegalArgumentException("code 13") to false,
        )
        for ((failure, expected) in cases) assertEquals("$failure", expected, failure.isStoreFailure())
    }

    @Test
    fun `a disk that takes no write is told from every other failure`() {
        val cases = listOf(
            SQLiteFullException("database or disk is full (code 13 SQLITE_FULL)") to true,
            IllegalStateException(SQLiteException("disk I/O error (code 778 SQLITE_IOERR_WRITE)")) to true,
            SQLiteException("disk I/O error (code 1034 SQLITE_IOERR_FSYNC)") to true,
            SQLiteException("disk I/O error (code 1290 SQLITE_IOERR_DIR_FSYNC)") to true,
            SQLiteException("disk I/O error (code 1546 SQLITE_IOERR_TRUNCATE)") to true,
            SQLiteException("disk I/O error (code 266 SQLITE_IOERR_READ)") to false,
            SQLiteException("disk I/O error (code 522 SQLITE_IOERR_SHORT_READ)") to false,
            SQLiteException("disk I/O error (code 10 SQLITE_IOERR)") to false,
            SQLiteException("[SQLITE_FULL] Insertion failed because database is full (database or disk is full) (code 13)") to true,
            IllegalStateException(NaviaStoreException(13)) to true,
            IOException("write failed: ENOSPC (No space left on device)") to true,
            IOException("There is not enough space on the disk") to true,
            IOException("connection reset") to false,
            SQLiteDatabaseCorruptException("database disk image is malformed (code 11 SQLITE_CORRUPT)") to false,
            SQLiteConstraintException("UNIQUE constraint failed (code 1555 SQLITE_CONSTRAINT_PRIMARYKEY)") to false,
            KeyGateClosedException(KeyGate.Site.DATABASE_PASSPHRASE) to false,
        )
        for ((failure, expected) in cases) assertEquals("$failure", expected, failure.isDiskFailure())
    }

    @Test
    fun `a database another connection holds is told from every other failure`() {
        val cases = listOf(
            SQLiteDatabaseLockedException("database is locked (code 5 SQLITE_BUSY)") to true,
            IllegalStateException(SQLiteException("database is locked (code 517 SQLITE_BUSY_SNAPSHOT)")) to true,
            SQLiteException("[SQLITE_BUSY] The database file is locked (database is locked) (code 5)") to true,
            DidCommException.DatabaseException("Database error: Backend error\nCaused by: error returned from database: (code: 5) database is locked") to true,
            SQLiteException("database table is locked (code 6 SQLITE_LOCKED)") to false,
            SQLiteConstraintException("UNIQUE constraint failed (code 1555 SQLITE_CONSTRAINT_PRIMARYKEY)") to false,
            IOException("connection reset") to false,
        )
        for ((failure, expected) in cases) assertEquals("$failure", expected, failure.isBusyStore())
    }
}
