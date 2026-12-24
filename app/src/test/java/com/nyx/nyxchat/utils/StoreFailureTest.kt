package com.nyx.nyxchat.utils

import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabaseCorruptException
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

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class StoreFailureTest {

    @Test
    fun `a store that cannot read or write is told from a row or a message it refuses`() {
        val cases = listOf(
            SQLiteFullException("database or disk is full (code 13 SQLITE_FULL)") to true,
            SQLiteException("disk I/O error (code 1802 SQLITE_IOERR_FSTAT)") to true,
            SQLiteException("Error code: 13, message: database or disk is full") to true,
            SQLiteDatabaseCorruptException("no code") to true,
            IllegalStateException(ChatsDamagedException(IllegalStateException())) to true,
            KeyGateClosedException(KeyGate.Site.DATABASE_PASSPHRASE) to true,
            SQLiteConstraintException("UNIQUE constraint failed (code 1555 SQLITE_CONSTRAINT_PRIMARYKEY)") to false,
            SQLiteException("no such column (code 1 SQLITE_ERROR)") to false,
            IllegalArgumentException("code 13") to false,
        )
        for ((failure, expected) in cases) assertEquals("$failure", expected, failure.isStoreFailure())
    }
}
