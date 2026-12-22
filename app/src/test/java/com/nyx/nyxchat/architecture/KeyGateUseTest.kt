package com.nyx.nyxchat.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ratchet for where the KeyGate (`docs/protocols/push.md`, "What a woken app does") is used: the session opens and
 * closes it, PIN setup opens it through the key vault, the duress erase closes it (it only ever
 * drops the keys, at a point where the vault is already destroyed), and the places that read a key or open a
 * store go through it: the gate's own two getters, and Navia's open. A new caller of either kind is
 * a change to the design, not a detail, so it has to be added here on purpose.
 */
class KeyGateUseTest {

    @Test
    fun `only the session, the vault's PIN setup and the duress erase open or close the key gate`() {
        val callers = LayerSources.scanLayer("", OPEN_OR_CLOSE).map { it.path }.toSet()

        assertEquals(setOf(SESSION, VAULT, DURESS_ERASE), callers)
        // The erase closes the gate and never opens it
        assertTrue(LayerSources.scanLayer("", OPEN_OR_CLOSE).filter { it.path == DURESS_ERASE }.all { it.name.contains("close") })
    }

    @Test
    fun `the key gate's two getters check the two sites, and nothing else reads a key`() {
        val sites = LayerSources.scanLayer("domain/auth", SITE).filter { it.path == GATE }.map { it.name }.toSet()

        assertEquals(setOf("Site.DATABASE_PASSPHRASE", "Site.NAVIA_OPEN"), sites)
        assertEquals(
            setOf("data/crypto/DatabaseEncryptionHelper.kt", SESSION_HELPER, "data/navia/NaviaManager.kt", RATCHET_KEY, "desktop/di/DatabaseModule.kt"),
            LayerSources.scanLayer("", KEY_READ).map { it.path }.toSet(),
        )
    }

    @Test
    fun `the key gate is checked once at Navia's open and nowhere else outside the gate`() {
        val checks = LayerSources.scanLayer("", REQUIRE_OPEN)
            .filter { it.path != GATE }
            .groupingBy { it.path }
            .eachCount()

        assertEquals(KEY_SITES.keys.associateWith { 1 }, checks)
    }

    @Test
    fun `each key site checks its own site`() {
        KEY_SITES.forEach { (path, site) ->
            val sites = LayerSources.scanLayer("", SITE).filter { it.path == path }.map { it.name }.toSet()
            assertEquals("$path checks the wrong site", setOf("Site.$site"), sites)
        }
    }

    @Test
    fun `only the gate, the session, the vault, the duress erase, the key sites and the socket name the key gate`() {
        val files = LayerSources.scanLayer("", NAMES_GATE).map { it.path }.toSet()

        assertEquals(KNOWN_USERS, files)
    }

    @Test
    fun `the push path names no key gate, since the device push key needs none`() {
        val pushFiles = LayerSources.scanLayer(PUSH, NAMES_GATE).map { it.path }

        assertEquals(emptyList<String>(), pushFiles)
        assertTrue("the scan read no push source", LayerSources.sources(PUSH).size >= MIN_PUSH_SOURCES)
    }

    private companion object {
        const val GATE = "domain/auth/KeyGate.kt"

        /** Background delivery: its device push key and push state key are Keystore keys that no PIN guards (R1). */
        const val PUSH = "data/push"
        const val MIN_PUSH_SOURCES = 10
        const val SESSION = "domain/auth/AuthenticationStateManager.kt"

        const val VAULT = "data/crypto/KeyVault.kt"
        const val DURESS_ERASE = "domain/security/DuressWipe.kt"
        const val SESSION_HELPER = "data/crypto/SessionOpenHelper.kt"

        /** The ratchet's pickle key is derived from the database passphrase, and the engine is refused while the gate is closed. */
        const val RATCHET_KEY = "data/ratchet/RatchetCrypto.kt"

        /** The one explicit check outside the gate: Navia's open, before it constructs the native interface. */
        val KEY_SITES = mapOf("data/navia/NaviaManager.kt" to "NAVIA_OPEN")

        /**
         * Every main file that names the gate: itself, its exception, the session, the vault that
         * loads it, the duress erase that closes it, the consumers of its keys (the database, the session open, the ratchet's pickle key), and the socket and its inbound pipeline, which read the refusal count to
         * warn about a message its handlers left incomplete.
         */
        val KNOWN_USERS = setOf(
            GATE,
            "domain/auth/KeyGateClosedException.kt",
            SESSION,
            VAULT,
            DURESS_ERASE,
            // The device wipe asks whether the gate is open before it closes the database
            "data/transfer/DeviceWipeImpl.kt",
            "data/crypto/DatabaseEncryptionHelper.kt",
            SESSION_HELPER,
            RATCHET_KEY,
            "data/websocket/WebSocketManager.kt",
            "data/websocket/InboundPipeline.kt",
            "data/local/database/EndOnLock.kt",
            // The desktop component hands the gate to the lock watcher
            "desktop/di/DesktopComponent.kt",
            // The desktop database is opened under the passphrase the gate holds
            "desktop/di/DatabaseModule.kt",
            // The vault's test kit opens a gate over a test key
            "data/crypto/KeyVaultTestKit.kt",
        ) + KEY_SITES.keys

        /** A read of a key from the gate. */
        val KEY_READ = Regex("""\b(?:keyGate|gate)\s*\.\s*(?:dbPassphrase|naviaSeed)\s*\(""")

        val OPEN_OR_CLOSE = Regex("""\b[kK]eyGate\s*\.\s*(?:open|close)\s*\(""")
        val REQUIRE_OPEN = Regex("""\brequireOpen\s*\(""")
        val SITE = Regex("""\bSite\.[A-Z_]+""")
        val NAMES_GATE = Regex("""\bKeyGate\w*\b""")
    }
}
