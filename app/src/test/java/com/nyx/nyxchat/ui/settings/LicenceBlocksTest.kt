package com.nyx.nyxchat.ui.settings

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import com.nyx.nyxchat.ui.settings.licences.LicenceBlock
import com.nyx.nyxchat.ui.settings.licences.inlineAnnotated
import com.nyx.nyxchat.ui.settings.licences.licenceColumnRes
import com.nyx.nyxchat.ui.settings.licences.licenceHeadingRes
import com.nyx.nyxchat.ui.settings.licences.licenceReaderNotes
import com.nyx.nyxchat.ui.settings.licences.parseLicenceBlocks
import com.nyx.nyxchat.ui.settings.licences.shownLicenceBlocks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LicenceBlocksTest {
    private val file = File("../THIRD_PARTY_NOTICES.md").readText()
    private val notices = parseLicenceBlocks(file)
    private val shown = shownLicenceBlocks(notices)

    @Test
    fun `every heading and column of the notices has a text or is a name kept as it is`() {
        val headings = notices.filterIsInstance<LicenceBlock.Heading>()
        assertEquals(listOf("Third-party notices"), headings.filter { it.level == 1 }.map { it.text })
        val unnamed = headings.filter { it.level > 1 && licenceHeadingRes(it.text) == null && !KEPT_HEADINGS.matches(it.text) }
        assertEquals(emptyList<LicenceBlock.Heading>(), unnamed)

        val columns = notices.filterIsInstance<LicenceBlock.TableRow>().filter { it.isHeader }.flatMap { it.cells }
        assertEquals(emptyList<String>(), columns.filter { licenceColumnRes(it) == null }.distinct())
    }

    @Test
    fun `only the title and the named notes for a reader of the repository are left out`() {
        val paragraphs = notices.filterIsInstance<LicenceBlock.Paragraph>()
        licenceReaderNotes.forEach { note -> assertEquals(note, 1, paragraphs.count { it.text.startsWith(note) }) }

        val leftOut = notices.filterNot { it in shown }

        assertEquals(licenceReaderNotes.size + 1, leftOut.size)
        assertEquals(listOf(LicenceBlock.Heading(1, "Third-party notices")), leftOut.filterNot { it is LicenceBlock.Paragraph })
    }

    @Test
    fun `every Go module of the library has its licence text on the screen, at its version`() {
        val go = shown.dropWhile { it != LicenceBlock.Heading(2, "Go modules of go-pt") }.drop(1).takeWhile { it !is LicenceBlock.Heading }
        val modules = go.filterIsInstance<LicenceBlock.TableRow>().filterNot { it.isHeader }.map { it.cells }
        val texts = shown.dropWhile { it != LicenceBlock.Heading(2, "Licence texts of the Go modules") }
            .filterIsInstance<LicenceBlock.Code>()
            .joinToString("\n") { it.text }

        assertTrue("no Go module table", modules.isNotEmpty())
        val missing = modules.map { (path, version, licence) -> "$path $version ($licence)" }.filterNot { "\n$it\n" in texts }
        assertEquals(emptyList<String>(), missing)
    }

    @Test
    fun `no copyright line and no notice a licence asks for is left out`() {
        val screen = shown.joinToString("\n") { textOf(it) }
        val leftOut = notices.filterNot { it in shown }.joinToString("\n") { textOf(it) }

        assertEquals(COPYRIGHT.findAll(file).count(), COPYRIGHT.findAll(screen).count())
        assertEquals(null, COPYRIGHT.find(leftOut)?.value)
        REQUIRED_NOTICES.forEach { notice ->
            assertTrue(notice, screen.contains(notice))
            assertTrue(notice, !leftOut.contains(notice))
        }
    }

    private fun textOf(block: LicenceBlock) = when (block) {
        is LicenceBlock.Heading -> block.text
        is LicenceBlock.TableRow -> block.cells.joinToString(" ")
        is LicenceBlock.ListItem -> block.text
        is LicenceBlock.Code -> block.text
        is LicenceBlock.Paragraph -> block.text
    }

    @Test
    fun `notices are cut into blocks`() {
        val cases = listOf(
            "## Fonts" to listOf(LicenceBlock.Heading(2, "Fonts")),
            "<!-- navia:begin -->\n## Fonts\n<!-- navia:end -->" to listOf(LicenceBlock.Heading(2, "Fonts")),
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

    private companion object {
        /** The headings that are names of products and licences, the same in every language. */
        val KEPT_HEADINGS = Regex(
            "SQLCipher for Android .+|Tabler Icons|Signal-Android|MIT|MIT-0|Apache-2\\.0( LLVM exception)?|BSD-[23]-Clause|ISC|Zlib|0BSD|" +
                "Unicode-3\\.0|MPL-2\\.0|CC0-1\\.0|Unlicense|BSL-1\\.0|CDLA-Permissive-2\\.0",
        )
        val COPYRIGHT = Regex("Copyright|©")

        /** What a licence asks to be said, besides the copyright lines and the licence texts. */
        val REQUIRED_NOTICES = listOf(
            "Google's proprietary SDKs, used under Google's terms",
            "OpenSSL 3.5 (Apache-2.0)",
            "their source is at <https://crates.io>",
            "FFmpeg is under the GNU Lesser General Public License",
            "the exact corresponding source and the build script are published",
            "SIL Open Font License, Version 1.1",
            "Licence: AGPL-3.0-only",
            "Navia itself is under the AGPL-3.0",
            "each text applies with that holder's name",
        )
    }
}
