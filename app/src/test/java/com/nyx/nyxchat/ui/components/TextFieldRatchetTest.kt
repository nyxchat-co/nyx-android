package com.nyx.nyxchat.ui.components

import com.nyx.nyxchat.architecture.LayerSources
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every form input is [GlassTextField], so the app has one field look. The chat composer is not a
 * form field and keeps its own text input, and the search fields of the desktop window share one input of their own, SearchInput;
 * nothing else may build a Material or raw one.
 */
class TextFieldRatchetTest {
    @Test
    fun `no source outside the field component and the composer builds a raw text field`() {
        val sources = LayerSources.sources("").asSequence().filter { it.isFile && it.extension == "kt" && it.name !in ALLOWED }.toList()
        assertTrue("the source tree was not found from ${File(".").absolutePath}", sources.size > 100)

        val offenders = sources.filter { PATTERN.containsMatchIn(LayerSources.blankComments(it.readText())) }.map { it.name }
        assertTrue("raw text fields outside GlassTextField:\n" + offenders.joinToString("\n"), offenders.isEmpty())
    }

    @Test
    fun `the scan matches each raw field and spares the glass one`() {
        listOf("OutlinedTextField(", "TextField(", "BasicTextField(", "BasicSecureTextField(").forEach {
            assertTrue("$it is not matched", PATTERN.containsMatchIn("x = $it value = v)"))
        }
        assertTrue(!PATTERN.containsMatchIn("GlassTextField(value = v)"))
    }

    private companion object {
        val ALLOWED = setOf("GlassTextField.kt", "ChatComposerBar.kt", "SearchInput.kt")
        val PATTERN = Regex("""(?<![A-Za-z])(Outlined|BasicSecure|Basic)?TextField\(""")
    }
}
