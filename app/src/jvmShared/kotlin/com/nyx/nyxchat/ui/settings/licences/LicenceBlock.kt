package com.nyx.nyxchat.ui.settings.licences

import com.nyx.nyxchat.R

/** A fenced licence text of hundreds of lines is cut into runs of this many lines. */
private const val MAX_CODE_LINES = 40

/** One piece of the notices, cut from the Markdown subset `THIRD_PARTY_NOTICES.md` uses. */
internal sealed interface LicenceBlock {
    data class Heading(val level: Int, val text: String) : LicenceBlock

    data class TableRow(val cells: List<String>, val isHeader: Boolean) : LicenceBlock

    data class ListItem(val text: String) : LicenceBlock

    data class Code(val text: String) : LicenceBlock

    data class Paragraph(val text: String) : LicenceBlock
}

/** The file's own title, for which the screen has its title and its introduction. */
private const val FILE_TITLE = "Third-party notices"

/**
 * The notes of the file for a reader of the repository (build commands, file paths, versions), each by how it
 * begins. None holds a copyright line or a notice a licence asks for. A paragraph that is not named here is
 * shown, so a new or reworded one is never left out unseen.
 */
internal val licenceReaderNotes = listOf(
    "Nyx for Android is under the GNU Affero General Public License",
    "The libraries of the play release runtime classpath",
    "Most libraries are Apache-2.0",
    "The encrypted SQLite of the app's database",
    "The Snowflake (BSD-3-Clause) and webtunnel (MIT) bridge clients",
    "The Linux build is a minimal LGPL one",
    "The interface icons",
    "The 2048 words of the backup's recovery phrase",
    "The emoji of the full reaction picker",
)

/** What the screen draws of the file: everything but its title and the notes for a reader of the repository. */
internal fun shownLicenceBlocks(blocks: List<LicenceBlock>): List<LicenceBlock> = blocks.filterNot { block ->
    when (block) {
        is LicenceBlock.Heading -> block.level == 1 && block.text == FILE_TITLE
        is LicenceBlock.Paragraph -> licenceReaderNotes.any(block.text::startsWith)
        else -> false
    }
}

/** The text of the app's language for a heading of the file; null for a name of a product or a licence, shown as it is. */
internal fun licenceHeadingRes(heading: String): Int? = when (heading) {
    "Android libraries (Gradle)" -> R.string.licences_section_android
    "Play build only" -> R.string.licences_section_play_only
    "Native code: Navia" -> R.string.licences_section_native
    "Rust crates of navia" -> R.string.licences_section_rust
    "Go modules of go-pt" -> R.string.licences_section_go
    "FFmpeg (desktop voice notes, Linux only)" -> R.string.licences_section_ffmpeg
    "Fonts" -> R.string.licences_section_fonts
    "BIP-39 English word list" -> R.string.licences_section_word_list
    "Unicode emoji data" -> R.string.licences_section_emoji
    "Licence texts" -> R.string.licences_section_texts
    "Licence texts of the Go modules" -> R.string.licences_section_go_texts
    else -> null
}

/** The text of the app's language for a column header of the file's tables. */
internal fun licenceColumnRes(header: String): Int? = when (header) {
    "Library" -> R.string.licences_column_library
    "Crate", "Module" -> R.string.licences_column_package
    "Version" -> R.string.licences_column_version
    "Licence" -> R.string.licences_column_licence
    "Copyright" -> R.string.licences_column_copyright
    else -> null
}

internal fun parseLicenceBlocks(text: String): List<LicenceBlock> {
    val blocks = mutableListOf<LicenceBlock>()
    val paragraph = mutableListOf<String>()
    var code: MutableList<String>? = null
    var inTable = false

    fun endParagraph() {
        if (paragraph.isNotEmpty()) blocks += LicenceBlock.Paragraph(paragraph.joinToString("\n"))
        paragraph.clear()
    }

    fun endCode() {
        code.orEmpty().chunked(MAX_CODE_LINES).forEach { blocks += LicenceBlock.Code(it.joinToString("\n")) }
        code = null
    }

    for (line in text.lines()) {
        val trimmed = line.trim()
        val fenced = code
        when {
            fenced != null -> {
                if (trimmed.startsWith("```")) endCode() else fenced += line
            }
            trimmed.startsWith("```") -> {
                endParagraph()
                inTable = false
                code = mutableListOf()
            }
            // The markers of the generated parts are comments, which Markdown does not show
            trimmed.isEmpty() || (trimmed.startsWith("<!--") && trimmed.endsWith("-->")) -> {
                endParagraph()
                inTable = false
            }
            trimmed.startsWith("#") && trimmed.dropWhile { it == '#' }.startsWith(" ") -> {
                endParagraph()
                inTable = false
                val level = trimmed.takeWhile { it == '#' }.length
                blocks += LicenceBlock.Heading(level, trimmed.drop(level).trim())
            }
            trimmed.startsWith("|") -> {
                endParagraph()
                val cells = trimmed.removePrefix("|").removeSuffix("|").split("|").map { it.trim() }
                if (!cells.all { cell -> cell.isNotEmpty() && cell.all { it == '-' || it == ':' } }) {
                    blocks += LicenceBlock.TableRow(cells, isHeader = !inTable)
                    inTable = true
                }
            }
            trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                endParagraph()
                inTable = false
                blocks += LicenceBlock.ListItem(trimmed.drop(2))
            }
            else -> {
                inTable = false
                paragraph += trimmed
            }
        }
    }
    if (code != null) endCode()
    endParagraph()
    return blocks
}
