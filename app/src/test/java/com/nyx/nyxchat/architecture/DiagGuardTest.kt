package com.nyx.nyxchat.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Ratchet for the diagnostic log (`diagnostics-2026-12-12.md`, section 3): a line is written by navia's `diag_line`
 * and stored in `diag_event`, and both stay inside `data/diag`. Every other class logs through
 * `DiagLog.event`, whose parameters are integers, and no logger of the app feeds the log, so a
 * free-text log line can never reach a report.
 */
class DiagGuardTest {

    @Test
    fun `only data diag writes a line or the table`() {
        val found = LAYERS.flatMap { LayerSources.scanLayer(it, WRITERS) }
            .filterNot { it.path.startsWith("data/diag/") || it.path == "data/backup/ExportScope.kt" }

        assertEquals("a line or the diag table outside data/diag:\n" + found.joinToString("\n"), emptyList<SourceReference>(), found)
    }

    @Test
    fun `the loggers have no path into the log`() {
        val found = LayerSources.scanLayer("utils", DIAG)

        assertEquals("Logger reaches the diagnostic log:\n" + found.joinToString("\n"), emptyList<SourceReference>(), found)
    }

    @Test
    fun `the scan sees what it forbids`() {
        val source = """
            package com.nyx.nyxchat.data.sample

            import uniffi.navia_core.diagLine

            // diag_event in a comment
            val sql = "DELETE FROM diag_event"
        """.trimIndent()

        assertEquals(2, LayerSources.scan(source, WRITERS).size)
    }

    private companion object {
        val LAYERS = listOf("ui", "data", "domain", "di", "utils")
        val WRITERS = Regex("""\bdiag(?:Crash)?Line\b|diag_event""")
        val DIAG = Regex("""\bDiagLog\b|\.data\.diag\b""")
    }
}
