package com.nyx.nyxchat.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import com.nyx.nyxchat.R
import com.nyx.nyxchat.resources.LocalResourceLocale
import com.nyx.nyxchat.resources.AndroidResources
import java.io.File
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

/** The golden files are what Android resolves (`ResourceGoldenTest` in :app); the desktop target must read the same text. */
class ResourceParityTest {
    @Test
    fun `every string and plural of every locale resolves as it does on Android`() {
        val strings = ids(R.string::class.java)
        val plurals = ids(R.plurals::class.java)
        val goldens = File("../app/src/fixtures/resources").listFiles { f -> f.extension == "golden" }!!.sortedBy { it.name }
        assertEquals(13, goldens.size)

        for (golden in goldens) {
            val locale = Locale.forLanguageTag(golden.nameWithoutExtension)
            val resolved = strings.map { (name, id) -> "s $name=${escape(AndroidResources.string(id, locale))}" } +
                plurals.flatMap { (name, id) -> QUANTITIES.map { "p $name@$it=${escape(AndroidResources.plural(id, it, locale))}" } }
            val expected = golden.readLines()
            assertEquals(expected.size, resolved.size, "lines of ${golden.nameWithoutExtension}")
            assertEquals(emptyList(), expected.zip(resolved).filter { (android, desktop) -> android != desktop }.take(5), "differences in ${golden.nameWithoutExtension}")
        }
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun `arguments and plural quantities go through the composable resource functions`() = runComposeUiTest {
        var pin = ""
        var members = ""
        var arabic = ""
        setContent {
            pin = stringResource(R.string.error_pin_invalid_length, 6)
            members = pluralStringResource(R.plurals.group_member_count, 1, 1)
            CompositionLocalProvider(LocalResourceLocale provides Locale.forLanguageTag("ar")) {
                arabic = pluralStringResource(R.plurals.group_member_count, 2, 2)
            }
        }
        waitForIdle()

        assertEquals("PIN must be 6 digits", pin)
        assertEquals("1 member", members)
        assertEquals(String.format(Locale.forLanguageTag("ar"), AndroidResources.plural(R.plurals.group_member_count, 2, Locale.forLanguageTag("ar")), 2), arabic)
    }

    private fun ids(type: Class<*>) = type.fields.filter { it.type == Int::class.javaPrimitiveType && !it.name.startsWith("$") }.map { it.name to it.getInt(null) }.sortedBy { it.first }

    private fun escape(text: String) = text.replace("\\", "\\\\").replace("\n", "\\n").replace("\t", "\\t")

    private companion object {
        val QUANTITIES = listOf(0, 1, 2, 3, 4, 5, 10, 11, 12, 21, 22, 25, 100, 101, 111, 1_000_000)
    }
}
