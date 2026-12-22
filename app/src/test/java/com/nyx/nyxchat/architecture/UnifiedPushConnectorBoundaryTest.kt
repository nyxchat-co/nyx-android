package com.nyx.nyxchat.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ratchet (`docs/protocols/push.md`, "What a woken app does"): the UnifiedPush connector is named in two
 * files and nowhere else. `NyxUnifiedPushService` is what the connector starts, and
 * `ConnectorUnifiedPushGateway` is the one implementation of the seam that the registrar and the
 * Settings screens go through. Everything else works on [com.nyx.nyxchat.data.push.UnifiedPushGateway]
 * and on plain Kotlin types, so a connector upgrade changes two files and the registrar is tested
 * without it.
 *
 * It reads source text outside comments ([LayerSources]), by import or qualified name.
 */
class UnifiedPushConnectorBoundaryTest {

    @Test
    fun `only the service and the gateway implementation name the connector`() {
        val references = LayerSources.scanLayer("", CONNECTOR)

        assertEquals(
            "the connector named outside the service and the gateway:\n" + references.filter { it.path !in CONNECTOR_FILES }.joinToString("\n"),
            CONNECTOR_FILES,
            references.map { it.path }.toSet(),
        )
    }

    @Test
    fun `the scan counts imports and qualified names while comments and look-alikes do not`() {
        val source = """
            package com.nyx.nyxchat.data.push

            import org.unifiedpush.android.connector.UnifiedPush

            /** Not [org.unifiedpush.android.connector.PushService]. */
            class Sample(private val other: org.unifiedpush.android.connector.data.PushEndpoint) {
                val named = "unifiedpush"
                fun unifiedPushGateway() = Unit
            }
        """.trimIndent()

        assertEquals(
            listOf(3 to "org.unifiedpush", 6 to "org.unifiedpush"),
            LayerSources.scan(source, CONNECTOR).map { it.line to it.name },
        )
    }

    @Test
    fun `the scan reads the real tree`() {
        assertTrue("found only ${LayerSources.sources("data/push").size} push sources", LayerSources.sources("data/push").size >= MIN_PUSH_SOURCES)
    }

    private companion object {
        val CONNECTOR = Regex("""\borg\.unifiedpush\b""")

        val CONNECTOR_FILES = setOf(
            "data/push/NyxUnifiedPushService.kt",
            "data/push/ConnectorUnifiedPushGateway.kt",
        )

        const val MIN_PUSH_SOURCES = 10
    }
}
