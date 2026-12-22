package com.nyx.nyxchat.ui.theme

import com.nyx.nyxchat.ui.platform.inAppScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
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
        assertEquals("sr-Cyrl", Locale.forLanguageTag("sr-Cyrl").inAppScript().toLanguageTag())
        assertEquals("de", Locale.GERMAN.inAppScript().toLanguageTag())
    }
}
