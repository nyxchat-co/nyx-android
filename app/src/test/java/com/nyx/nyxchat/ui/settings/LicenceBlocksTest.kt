package com.nyx.nyxchat.ui.settings

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import com.nyx.nyxchat.ui.settings.licences.LicenceBlock
import com.nyx.nyxchat.ui.settings.licences.inlineAnnotated
import com.nyx.nyxchat.ui.settings.licences.parseLicenceBlocks
import org.junit.Assert.assertEquals
import org.junit.Test

class LicenceBlocksTest {

    @Test
    fun `notices are cut into blocks`() {
        val cases = listOf(
            "## Fonts" to listOf(LicenceBlock.Heading(2, "Fonts")),
            "| Library | Version | Licence |\n|---|---|---|\n| okio | 3.9 | Apache-2.0 |" to listOf(
                LicenceBlock.TableRow(listOf("Library", "Version", "Licence"), isHeader = true),
                LicenceBlock.TableRow(listOf("okio", "3.9", "Apache-2.0"), isHeader = false),
            ),
            "| A | B |\n|---|---|\n| 1 | 2 |\n\n| C | D |\n|---|---|" to listOf(
                LicenceBlock.TableRow(listOf("A", "B"), isHeader = true),
                LicenceBlock.TableRow(listOf("1", "2"), isHeader = false),
                LicenceBlock.TableRow(listOf("C", "D"), isHeader = true),
            ),
            "- Inter: Copyright\n* Bricolage" to listOf(
                LicenceBlock.ListItem("Inter: Copyright"),
                LicenceBlock.ListItem("Bricolage"),
            ),
            "```text\n## not a heading\n    indented\n```\nafter" to listOf(
                LicenceBlock.Code("## not a heading\n    indented"),
                LicenceBlock.Paragraph("after"),
            ),
            "Uses **bold** and `code`.\nSecond line\n\nNext" to listOf(
                LicenceBlock.Paragraph("Uses **bold** and `code`.\nSecond line"),
                LicenceBlock.Paragraph("Next"),
            ),
        )
        cases.forEach { (text, expected) -> assertEquals(text, expected, parseLicenceBlocks(text)) }
    }

    @Test
    fun `a long fence is cut into runs of at most 40 lines`() {
        val body = (1..90).joinToString("\n") { "line $it" }

        val blocks = parseLicenceBlocks("```\n$body\n```")

        assertEquals(3, blocks.size)
        assertEquals(body, blocks.joinToString("\n") { (it as LicenceBlock.Code).text })
    }

    @Test
    fun `bold and links become spans`() {
        val text = inlineAnnotated("a **b** <https://x.org>", Color.Blue)

        assertEquals("a b https://x.org", text.text)
        assertEquals(true, text.spanStyles.any { it.item.fontWeight == FontWeight.Bold })
        assertEquals(1, text.getLinkAnnotations(0, text.length).size)
    }
}
