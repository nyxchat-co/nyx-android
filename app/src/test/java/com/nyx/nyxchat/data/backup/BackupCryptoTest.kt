package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.domain.backup.BackupKeySource
import com.nyx.nyxchat.domain.backup.PhraseParse
import com.nyx.nyxchat.domain.backup.TestRecoveryWordlist
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.SecureRandom

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class BackupCryptoTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var kit: BackupKit

    @Before
    fun setUp() {
        kit = BackupKit(tmp.newFolder())
    }

    private suspend fun seal(source: BackupKeySource, plaintext: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        kit.crypto.encryptingStream(out, source).use { it.write(plaintext) }
        return out.toByteArray()
    }

    @Test
    fun `should round trip a plaintext larger than several segments under a passphrase`() = runTest {
        val plain = ByteArray(3 * 1024 * 1024 + 17) { (it * 31).toByte() }
        val sealed = seal(BackupKitCompanion.passphrase(), plain)

        val opened = kit.crypto.decryptingStream(ByteArrayInputStream(sealed), BackupKitCompanion.passphrase())

        assertEquals(ArchiveHeader.MODE_PASSPHRASE, opened.header.mode)
        assertArrayEquals(plain, opened.stream.readBytes())
    }

    @Test
    fun `should write the header in the clear before the ciphertext`() = runTest {
        val sealed = seal(BackupKitCompanion.passphrase(), "x".toByteArray())
        assertEquals("NYXARCH1", String(sealed, 0, 8, Charsets.US_ASCII))
    }

    @Test
    fun `should not open under a wrong passphrase`() = runTest {
        val sealed = seal(BackupKitCompanion.passphrase(), "secret".toByteArray())
        try {
            kit.crypto.decryptingStream(ByteArrayInputStream(sealed), BackupKitCompanion.passphrase("wrong"))
            fail()
        } catch (_: ArchiveAuthException) {
        }
    }

    @Test
    fun `should open under a generated recovery phrase typed again untidily, and not under another`() = runTest {
        val wordlist = TestRecoveryWordlist.wordlist
        val phrase = wordlist.newPhrase(SecureRandom())
        val sealed = seal(BackupKeySource.Passphrase(phrase.chars()), "secret".toByteArray())
        val retyped = phrase.words.joinToString("  ") { it.uppercase() }.toCharArray()

        val opened = kit.crypto.decryptingStream(ByteArrayInputStream(sealed), BackupKeySource.Passphrase((wordlist.parse(retyped) as PhraseParse.Valid).phrase.chars()))

        assertArrayEquals("secret".toByteArray(), opened.stream.readBytes())
        try {
            kit.crypto.decryptingStream(ByteArrayInputStream(sealed), BackupKeySource.Passphrase(wordlist.newPhrase(SecureRandom()).chars()))
            fail()
        } catch (_: ArchiveAuthException) {
        }
    }

    @Test
    fun `should fail on a flipped byte in the header, because the header is the associated data`() = runTest {
        val sealed = seal(BackupKitCompanion.passphrase(), "secret".toByteArray())
        sealed[40] = (sealed[40].toInt() xor 1).toByte() // archive id
        try {
            kit.crypto.decryptingStream(ByteArrayInputStream(sealed), BackupKitCompanion.passphrase())
            fail()
        } catch (_: ArchiveAuthException) {
        }
    }

    @Test
    fun `should fail on a flipped byte in the ciphertext and on a truncation`() = runTest {
        val plain = ByteArray(2_500_000) { 3 }
        val sealed = seal(BackupKitCompanion.passphrase(), plain)

        val flipped = sealed.copyOf().also { it[sealed.size - 100] = (it[sealed.size - 100].toInt() xor 1).toByte() }
        try {
            kit.crypto.decryptingStream(ByteArrayInputStream(flipped), BackupKitCompanion.passphrase()).stream.readBytes()
            fail()
        } catch (_: IOException) {
        }

        // Cut exactly at a segment boundary, the case a hash chain exists to catch.
        val cut = sealed.copyOf(ArchiveHeader.SIZE + 1024 * 1024 * 2)
        try {
            kit.crypto.decryptingStream(ByteArrayInputStream(cut), BackupKitCompanion.passphrase()).stream.readBytes()
            fail()
        } catch (_: IOException) {
        }
    }

    @Test
    fun `should take a 32 byte session key in mode 2 and refuse the other mode`() = runTest {
        val key = ByteArray(32) { it.toByte() }
        val sealed = seal(BackupKeySource.Session(key.copyOf()), "hi".toByteArray())

        val opened = kit.crypto.decryptingStream(ByteArrayInputStream(sealed), BackupKeySource.Session(key.copyOf()))
        assertEquals(ArchiveHeader.MODE_SESSION, opened.header.mode)
        assertArrayEquals("hi".toByteArray(), opened.stream.readBytes())

        try {
            kit.crypto.decryptingStream(ByteArrayInputStream(sealed), BackupKitCompanion.passphrase())
            fail()
        } catch (_: ArchiveCorruptException) {
        }
        try {
            BackupKeySource.Session(ByteArray(31))
            fail()
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun `should open on a low RAM device an archive written with 128 MiB`() = runTest {
        // Given - an archive a normal device wrote: Argon2id at 128 MiB
        val sealed = seal(BackupKitCompanion.passphrase(), "from a bigger phone".toByteArray())
        assertEquals(128 * 1024, ArchiveHeader.read(ByteArrayInputStream(sealed)).first.argon2.memoryKib)
        val low = BackupCrypto(kit.navia, { true }, java.security.SecureRandom())

        // When
        val opened = low.decryptingStream(ByteArrayInputStream(sealed), BackupKitCompanion.passphrase())

        // Then
        assertArrayEquals("from a bigger phone".toByteArray(), opened.stream.readBytes())
    }

    @Test
    fun `should pick 64 MiB on a low RAM device and 128 MiB otherwise`() {
        val low = BackupCrypto(kit.navia, { true }, java.security.SecureRandom())
        assertEquals(64 * 1024, low.passphraseParams().memoryKib)
        assertEquals(128 * 1024, kit.crypto.passphraseParams().memoryKib)
        assertEquals(3, kit.crypto.passphraseParams().iterations)
        assertEquals(1, kit.crypto.passphraseParams().parallelism)
        assertTrue(low.newHeader(BackupKitCompanion.passphrase()).salt.any { it != 0.toByte() })
    }
}

internal object BackupKitCompanion {
    fun passphrase(text: String = BackupKit.PASSPHRASE) = BackupKit.passphrase(text)
}
