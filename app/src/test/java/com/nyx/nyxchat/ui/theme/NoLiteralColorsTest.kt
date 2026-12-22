package com.nyx.nyxchat.ui.theme

import com.nyx.nyxchat.architecture.LayerSources
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A literal colour in UI code is dark-only by construction: it stays put when the palette changes.
 * Every colour comes from the theme ([NyxColors]), so outside `ui/theme` the sources spell none.
 */
class NoLiteralColorsTest {
    @Test
    fun `no source outside the theme spells a colour or a colour of the old dark-only palette`() {
        val sources = kotlinFiles().filterNot { it.path.contains("/ui/theme/") }
        assertTrue("the source tree was not found from ${File(".").absolutePath}", sources.size > 100)

        val offenders = sources.flatMap { file ->
            val code = withoutComments(file.readText())
            FORBIDDEN.mapNotNull { (name, pattern) -> if (pattern.containsMatchIn(code)) "${file.name}: $name" else null }
        }

        assertTrue("literal colours outside ui/theme:\n" + offenders.joinToString("\n"), offenders.isEmpty())
    }

    @Test
    fun `the scan sees what it is told to forbid`() {
        FORBIDDEN.forEach { (name, pattern) ->
            assertTrue("$name is not matched by its own example", pattern.containsMatchIn(EXAMPLES.getValue(name)))
        }
        assertTrue("Color" !in withoutComments("val a = 1 // Color(0xFF000000)\n/* Color.White */ val b = 2"))
    }

    private fun kotlinFiles(): List<File> = LayerSources.sources("").asSequence().filter { it.isFile && it.extension == "kt" }.toList()

    private fun withoutComments(source: String): String = source
        .replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
        .replace(Regex("//[^\\n]*"), "")

    private companion object {
        val FORBIDDEN = mapOf(
            "Color(0x" to Regex("""\bColor\(\s*0x"""),
            "Color.White" to Regex("""\bColor\.White\b"""),
            "Color.Black" to Regex("""\bColor\.Black\b"""),
            "NyxBackground" to Regex("""\bNyxBackground\b"""),
            "NyxErrorText" to Regex("""\bNyxErrorText\b"""),
            "NyxViolet" to Regex("""\bNyxViolet\b"""),
            "NyxAccentBrush" to Regex("""\bNyxAccentBrush\b"""),
            "NyxGroupAccent" to Regex("""\bNyxGroupAccent\b"""),
            "NyxOnlineGreen" to Regex("""\bNyxOnlineGreen\b"""),
        )
        val EXAMPLES = mapOf(
            "Color(0x" to "Modifier.background(Color(0xFF090C10))",
            "Color.White" to "tint = Color.White.copy(alpha = 0.5f)",
            "Color.Black" to "color = Color.Black",
            "NyxBackground" to "import com.nyx.nyxchat.ui.theme.NyxBackground",
            "NyxErrorText" to "color = NyxErrorText",
            "NyxViolet" to "primary = NyxViolet",
            "NyxAccentBrush" to ".background(NyxAccentBrush, shape)",
            "NyxGroupAccent" to "color = NyxGroupAccent",
            "NyxOnlineGreen" to "color = NyxOnlineGreen",
        )
    }
}
