package com.nyx.nyxchat.data.crypto

import android.content.Context
import com.nyx.nyxchat.data.local.database.AppDatabase
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import com.nyx.nyxchat.openWithTestKeys
import com.nyx.nyxchat.testKeys
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.mockito.kotlin.mock

/**
 * The key gate in front of the SQLCipher passphrase: [DatabaseEncryptionHelper] hands out the
 * passphrase the gate holds and nothing before a PIN, so building the database fails instead of
 * opening it with an empty key.
 */
class DatabaseEncryptionHelperTest {

    /** Closed, as in a process that has seen no PIN. */
    private val keyGate = KeyGate()

    private val helper = DatabaseEncryptionHelper(keyGate, SessionOpenHelperFactory(keyGate))

    @Test
    fun `getDatabasePassphrase with the key gate closed is refused at the passphrase site`() {
        // When
        val refusal = assertThrows(KeyGateClosedException::class.java) { helper.getDatabasePassphrase() }

        // Then
        assertEquals(KeyGate.Site.DATABASE_PASSPHRASE, refusal.site)
        assertEquals(1, keyGate.checkCount(KeyGate.Site.DATABASE_PASSPHRASE))
        assertEquals(1, keyGate.refusalCount(KeyGate.Site.DATABASE_PASSPHRASE))
    }

    @Test
    fun `getDatabasePassphrase with the key gate open is a copy of the gate's passphrase`() {
        // Given
        keyGate.openWithTestKeys()

        // When
        val passphrase = helper.getDatabasePassphrase()
        passphrase.fill(0)

        // Then - the caller zeroing its copy leaves the gate's
        assertArrayEquals(testKeys().dbPassphrase(), helper.getDatabasePassphrase())
        assertEquals(2, keyGate.checkCount(KeyGate.Site.DATABASE_PASSPHRASE))
        assertEquals(0, keyGate.refusalCount())
        assertNotSame(helper.getDatabasePassphrase(), helper.getDatabasePassphrase())
    }

    @Test
    fun `createEncryptedDatabase with the key gate closed is refused and builds nothing`() {
        // When
        val refusal = assertThrows(KeyGateClosedException::class.java) {
            helper.createEncryptedDatabase(mock<Context>(), AppDatabase::class.java, "nyx_encrypted.db")
        }

        // Then - no empty passphrase stands in for the refused one
        assertEquals(KeyGate.Site.DATABASE_PASSPHRASE, refusal.site)
    }
}
