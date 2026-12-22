package com.nyx.nyxchat.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Ratchet for the icon set: every glyph is a Tabler icon in `ui/icons/NyxIcons.kt`, drawn by
 * `NyxIcon`, so no screen reaches for a Material icon and the stroke stays 1.25 dp everywhere.
 */
class TablerIconsOnlyTest {

    @Test
    fun `no Material icon is imported`() {
        val found = LAYERS.flatMap { LayerSources.scanLayer(it, MATERIAL_ICONS) }

        assertEquals(
            "Material icons used; add the Tabler glyph to NyxIcons and draw it with NyxIcon:\n" + found.joinToString("\n"),
            emptyList<SourceReference>(),
            found,
        )
    }

    @Test
    fun `the scan sees what it forbids`() {
        val source = """
            package com.nyx.nyxchat.ui.sample

            import androidx.compose.material.icons.Icons
            import androidx.compose.material.icons.filled.Add

            // androidx.compose.material.icons in a comment
        """.trimIndent()

        assertEquals(2, LayerSources.scan(source, MATERIAL_ICONS).size)
    }

    private companion object {
        val LAYERS = listOf("ui", "data", "domain")
        val MATERIAL_ICONS = Regex("""androidx\.compose\.material\.icons""")
    }
}
