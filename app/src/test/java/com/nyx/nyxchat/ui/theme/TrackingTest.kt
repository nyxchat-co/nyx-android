package com.nyx.nyxchat.ui.theme

import com.nyx.nyxchat.architecture.LayerSources
import com.nyx.nyxchat.ui.platform.inAppScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

class TrackingTest {

    @Test
    fun `scripts the brand fonts lack are not tracked, Latin and Cyrillic are`() {
        listOf("ar", "fa", "he", "iw", "ja", "ko", "zh").forEach { assertFalse(it, Locale.forLanguageTag(it).isTracked()) }
        listOf("en", "de", "sr", "ru").forEach { assertTrue(it, Locale.forLanguageTag(it).isTracked()) }
    }

    @Test
    fun `a bare Serbian locale formats in Latin, an explicit script is kept`() {
        assertEquals("sr-Latn", Locale.forLanguageTag("sr").inAppScript().toLanguageTag())
        assertEquals("sr-Latn-RS", Locale.forLanguageTag("sr-Cyrl-RS").inAppScript().toLanguageTag())
        assertEquals("de", Locale.GERMAN.inAppScript().toLanguageTag())
    }

    @Test
    fun `no screen sets a negative letter spacing that skips tracked`() {
        val sources = LayerSources.sources("").filter { it.isFile && it.extension == "kt" && !it.path.contains("/ui/theme/") }
        assertTrue("the source tree was not found from ${File(".").absolutePath}", sources.size > 100)

        val offenders = sources.flatMap { file ->
            file.readLines().withIndex()
                .filter { (_, line) -> RAW_NEGATIVE_SPACING.containsMatchIn(line) && !line.contains("tracked(") }
                .map { (index, _) -> "${file.name}:${index + 1}" }
        }

        assertTrue("negative letter spacing outside tracked(), which Arabic, Persian, Japanese, Korean and Chinese titles break on:\n" + offenders.joinToString("\n"), offenders.isEmpty())
    }

    private companion object {
        val RAW_NEGATIVE_SPACING = Regex("""letterSpacing\s*=\s*(if\b.*)?\(?-|letterSpacing\s*=\s*[A-Z_]*LETTER_SPACING\b|style\s*=\s*size\.textStyle\b(?!\.)""")
    }
}
