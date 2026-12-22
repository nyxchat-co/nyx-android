package com.nyx.nyxchat.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ratchet: taps show no grey ripple or state layer; the theme swaps the indication for a no-op. */
class NoRippleTest {

    @Test
    fun `no ripple call remains in main sources`() {
        val hits = LayerSources.sources("").filter { it.extension == "kt" }
            .filter { f -> f.readLines().any { RIPPLE.containsMatchIn(it) } }
            .map { it.path }.toList()

        assertEquals("ripple still used in:\n" + hits.joinToString("\n"), emptyList<String>(), hits)
    }

    @Test
    fun `the theme provides the no-op indication and no ripple configuration`() {
        val theme = LayerSources.file("ui/theme/Theme.kt").readText()
        val androidIndication = LayerSources.file("ui/theme/PlatformIndication.kt")

        assertTrue(theme.contains("LocalIndication provides platformIndication("))
        assertTrue(androidIndication.path.contains("/src/main/"))
        assertTrue(androidIndication.readText().contains("= NoIndication"))
        assertTrue(theme.contains("LocalRippleConfiguration provides null"))
    }

    private companion object {
        val RIPPLE = Regex("""\bripple\(|rememberRipple""")
    }
}
