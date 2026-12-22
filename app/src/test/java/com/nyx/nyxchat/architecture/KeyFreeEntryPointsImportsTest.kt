package com.nyx.nyxchat.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ratchet for `docs/protocols/push.md`, "What a woken app does": the code a push or a notification action runs before
 * the PIN names nothing of the encrypted database, Navia or the key derivation. Those entry points
 * run in a process the user has not unlocked, where any of the three would derive a key the
 * KeyGate refuses.
 *
 * It catches direct references only, by import or qualified name outside comments ([LayerSources]);
 * a dependency reached through another class is the runtime KeyGate's and
 * [PrePinInjectionGraphTest]'s to catch.
 *
 * [KEY_FREE_ROOTS] lists the directories under the rule:
 * - `data/push`, which holds the push entry points (`NyxMessagingService` and
 *   `NyxUnifiedPushService`), their wake handler, the
 *   push state and the device push keys, and the registrar, which reaches the mediator only
 *   through its control client;
 * - `data/attachments/decode`, the isolated image decoder (`docs/protocols/attachments.md`, "On the device"), whose service
 *   runs in a process with no keys and no files at all, and whose client in the app holds none.
 * The pre-PIN call screen adds itself when it exists. [ENTRY_POINTS] pins that both entry points
 * stay under a root. [ALLOWED] is empty, and an entry that no longer matches fails, so the list
 * only ever shrinks.
 */
class KeyFreeEntryPointsImportsTest {

    @Test
    fun `the key-free entry points name no database, Navia or key derivation`() {
        val unexpected = KEY_FREE_ROOTS.flatMap { root -> LayerSources.scanLayer(root, FORBIDDEN) }.filter { it.allowKey !in ALLOWED }

        assertEquals(
            "a key-free entry point reaches the keys:\n" + unexpected.joinToString("\n"),
            emptyList<SourceReference>(),
            unexpected,
        )
    }

    @Test
    fun `every allowlist entry still matches a real reference`() {
        val found = KEY_FREE_ROOTS.flatMap { root -> LayerSources.scanLayer(root, FORBIDDEN) }.map { it.allowKey }.toSet()
        val stale = ALLOWED.filter { it !in found }

        assertEquals("fixed leaks still on the allowlist; delete them:\n" + stale.joinToString("\n"), emptyList<String>(), stale)
    }

    @Test
    fun `the push and decoder entry points and what they run sit under a key-free root`() {
        ENTRY_POINTS.forEach { path ->
            val root = KEY_FREE_ROOTS.firstOrNull { path.startsWith("$it/") }
            assertTrue("$path is under no key-free root", root != null)
            assertTrue("$path does not exist", LayerSources.sources(root!!).any { it.invariantSeparatorsPath.endsWith("/$path") })
        }
    }

    @Test
    fun `the scan reads the real entry point trees`() {
        KEY_FREE_ROOTS.forEach { root ->
            val sources = LayerSources.sources(root)
            assertTrue("found only ${sources.size} sources under $root", sources.size >= MIN_SOURCES)
        }
    }

    @Test
    fun `imports and qualified references count while comments and look-alike packages do not`() {
        val source = """
            package com.nyx.nyxchat.data.push

            import com.nyx.nyxchat.data.local.database.dao.MessageDao
            import com.nyx.nyxchat.data.navia.NaviaManager as Navia
            import com.nyx.nyxchat.data.crypto.*
            import com.nyx.nyxchat.data.localization.LocaleManager
            import com.nyx.nyxchat.data.push.PushStore

            /** Not [com.nyx.nyxchat.data.local.database.AppDatabase]. */
            class Sample(private val db: com.nyx.nyxchat.data.local.database.AppDatabase)
        """.trimIndent()

        assertEquals(
            listOf(
                3 to "com.nyx.nyxchat.data.local.database.dao.MessageDao",
                4 to "com.nyx.nyxchat.data.navia.NaviaManager",
                5 to "com.nyx.nyxchat.data.crypto.*",
                10 to "com.nyx.nyxchat.data.local.database.AppDatabase",
            ),
            LayerSources.scan(source, FORBIDDEN).map { it.line to it.name },
        )
    }

    private companion object {
        /** The directories, under the package root, whose code runs before the PIN or with no keys. */
        val KEY_FREE_ROOTS = listOf("data/push", "data/attachments/decode")

        /** The push entry point and the classes it runs before the PIN, and the isolated decoder's. */
        val ENTRY_POINTS = listOfNotNull(
            "data/push/NyxMessagingService.kt".takeIf { LayerSources.flavor == "play" },
            "data/push/NyxUnifiedPushService.kt",
            "data/push/PushEndpointSignal.kt",
            "data/push/PushWakeHandler.kt",
            "data/push/WakePayload.kt",
            "data/push/DevicePushKeys.kt",
            "data/push/PushStateStore.kt",
            "data/push/AndroidPushKeystore.kt",
            "data/attachments/decode/IsolatedImageDecoderService.kt",
            "data/attachments/decode/ImageDecodeEngine.kt",
            "data/attachments/decode/IsolatedProcess.kt",
        )

        /** Known leaks, as "<path> -> <qualified name>". Keep it empty; see the class KDoc. */
        val ALLOWED: Set<String> = emptySet()

        /** Each root holds at least this many sources, so a wrong root fails. */
        const val MIN_SOURCES = 3

        val FORBIDDEN = Regex("""\bcom\.nyx\.nyxchat\.data\.(?:local|navia|crypto)(?:\.(?:[A-Za-z_][A-Za-z0-9_]*|\*))+""")
    }
}
