package com.nyx.nyxchat.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ratchet for the PIN record: the unkeyed SHA-256 hashers the PIN used to be stored with,
 * `CryptoUtils.hashPin`, `CryptoUtils.hashValue` and `CryptoManager.hashValue` (the whole `CryptoManager` is gone), are gone, and no
 * main source names them again. A call to any of them would not compile; this keeps them from
 * coming back under the same names.
 *
 * No SHA-256 of a PIN is left: the key vault is the PIN's only verifier.
 */
class UnkeyedPinHashTest {

    @Test
    fun `CryptoUtils and CryptoManager hashValue are gone`() {
        assertThrows(ClassNotFoundException::class.java) { Class.forName("com.nyx.nyxchat.utils.CryptoUtils") }
        assertThrows(ClassNotFoundException::class.java) { Class.forName("com.nyx.nyxchat.data.crypto.CryptoManager") }
    }

    @Test
    fun `no main source names hashPin, hashValue or CryptoUtils`() {
        val found = LayerSources.scanLayer("", UNKEYED_HASHERS)

        assertEquals("unkeyed PIN hasher named again:\n" + found.joinToString("\n"), emptyList<SourceReference>(), found)
    }

    @Test
    fun `the scan reads the whole main tree`() {
        val paths = LayerSources.sources("").map { it.invariantSeparatorsPath }

        assertTrue(paths.any { it.endsWith("/data/crypto/KeyVault.kt") })
        assertTrue(paths.any { it.endsWith("/domain/auth/usecase/SetupPinUseCase.kt") })
        assertTrue(paths.any { it.endsWith("/ui/pinsetup/PinSetupViewModel.kt") })
    }

    @Test
    fun `the pattern catches a call and skips a comment`() {
        val source = """
            package com.nyx.nyxchat.sample

            import com.nyx.nyxchat.utils.CryptoUtils

            // the unkeyed hasher
            val a = CryptoUtils.hashPin(pin)
            val b = cryptoManager.hashValue(pin)
            val c = rehashPinCount
        """.trimIndent()

        assertEquals(
            listOf(3 to "CryptoUtils", 6 to "CryptoUtils", 6 to "hashPin", 7 to "hashValue"),
            LayerSources.scan(source, UNKEYED_HASHERS).map { it.line to it.name },
        )
    }

    private companion object {
        val UNKEYED_HASHERS = Regex("""\b(?:hashPin|hashValue|CryptoUtils)\b""")
    }
}
