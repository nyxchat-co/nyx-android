package com.nyx.nyxchat.data.crypto

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import com.nyx.nyxchat.openWithTestKeys
import com.nyx.nyxchat.testKeys
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * The SQLCipher open helper that holds the passphrase only while a session is open: it makes its
 * delegate on first use from the key gate, refuses while the gate is closed, and at the lock closes
 * the delegate, zeroes the passphrase the delegate was made with and drops both.
 */
class SessionOpenHelperTest {
    private val keyGate = KeyGate()
    private val configuration = SupportSQLiteOpenHelper.Configuration.builder(mock<Context>())
        .name("nyx_encrypted.db")
        .callback(mock())
        .build()

    /** The passphrase copies the delegate factory was handed, in order. */
    private val handedOut = mutableListOf<ByteArray>()
    private val delegates = mutableListOf<SupportSQLiteOpenHelper>()

    private fun newDelegate(): SupportSQLiteOpenHelper {
        val database: SupportSQLiteDatabase = mock()
        return mock<SupportSQLiteOpenHelper>().also {
            whenever(it.writableDatabase).thenReturn(database)
            whenever(it.readableDatabase).thenReturn(database)
            delegates += it
        }
    }

    private val helper = SessionOpenHelper(configuration, keyGate) { passphrase ->
        handedOut += passphrase
        SupportSQLiteOpenHelper.Factory { newDelegate() }
    }

    @Test
    fun `should refuse and make no delegate while the key gate is closed`() {
        // When
        val refusal = assertThrows(KeyGateClosedException::class.java) { helper.writableDatabase }

        // Then
        assertEquals(KeyGate.Site.DATABASE_PASSPHRASE, refusal.site)
        assertTrue(handedOut.isEmpty())
        assertFalse(helper.isOpen)
    }

    @Test
    fun `should open the delegate with the gate's passphrase and reuse it`() {
        // Given
        keyGate.openWithTestKeys()

        // When
        val first = helper.writableDatabase
        val second = helper.readableDatabase

        // Then
        assertSame(first, second)
        assertEquals(1, delegates.size)
        assertArrayEquals(rawKeySpec(testKeys().dbPassphrase()), handedOut.single())
        assertTrue(helper.isOpen)
        assertEquals("nyx_encrypted.db", helper.databaseName)
    }

    @Test
    fun `should close the delegate and zero the passphrase at the lock`() {
        // Given
        keyGate.openWithTestKeys()
        helper.writableDatabase

        // When
        helper.closeForLock()

        // Then
        verify(delegates.single()).close()
        assertTrue("the passphrase the delegate held is zeroed", handedOut.single().all { it == 0.toByte() })
        assertFalse(helper.isOpen)
    }

    @Test
    fun `should refuse after the lock once the gate has closed, with no passphrase left to open with`() {
        // Given
        keyGate.openWithTestKeys()
        helper.writableDatabase
        keyGate.close()
        helper.closeForLock()

        // When / Then
        assertThrows(KeyGateClosedException::class.java) { helper.writableDatabase }
        assertEquals(1, delegates.size)
    }

    @Test
    fun `should open a new delegate with a fresh copy after the next PIN`() {
        // Given
        keyGate.openWithTestKeys()
        helper.writableDatabase
        keyGate.close()
        helper.closeForLock()

        // When
        keyGate.openWithTestKeys()
        helper.writableDatabase

        // Then
        assertEquals(2, delegates.size)
        assertNotSame(handedOut[0], handedOut[1])
        assertArrayEquals(rawKeySpec(testKeys().dbPassphrase()), handedOut[1])
    }

    @Test
    fun `closing for the lock twice, or before any open, does nothing`() {
        helper.closeForLock()
        keyGate.openWithTestKeys()
        helper.writableDatabase
        helper.closeForLock()
        helper.closeForLock()

        verify(delegates.single()).close()
    }

    @Test
    fun `should carry a write-ahead logging choice made before and after the open to the delegate`() {
        // Given
        helper.setWriteAheadLoggingEnabled(true)
        keyGate.openWithTestKeys()

        // When
        helper.writableDatabase

        // Then
        verify(delegates.single()).setWriteAheadLoggingEnabled(true)

        // When - a later choice, and a reopen after the lock
        helper.setWriteAheadLoggingEnabled(false)
        verify(delegates.single()).setWriteAheadLoggingEnabled(false)
        keyGate.close()
        helper.closeForLock()
        keyGate.openWithTestKeys()
        helper.writableDatabase

        // Then
        verify(delegates[1]).setWriteAheadLoggingEnabled(false)
        verify(delegates[1], never()).setWriteAheadLoggingEnabled(true)
    }

    @Test
    fun `should zero the copy and rethrow when the delegate cannot be made`() {
        // Given
        keyGate.openWithTestKeys()
        val failing = SessionOpenHelper(configuration, keyGate) { passphrase ->
            handedOut += passphrase
            throw IllegalStateException("sqlcipher")
        }

        // When
        assertThrows(IllegalStateException::class.java) { failing.writableDatabase }

        // Then
        assertTrue(handedOut.single().all { it == 0.toByte() })
        assertFalse(failing.isOpen)
    }

    @Test
    fun `the factory's lock closes the helper it made, and a replacement closes the one before`() {
        // Given
        val factory = SessionOpenHelperFactory(keyGate)
        keyGate.openWithTestKeys()

        // When - nothing made yet
        runBlocking { factory.closeForLock() }
        val made = factory.create(configuration)

        // Then
        assertEquals("nyx_encrypted.db", made.databaseName)
        runBlocking { factory.closeForLock() }
        assertTrue(handedOut.isEmpty())
    }
}
