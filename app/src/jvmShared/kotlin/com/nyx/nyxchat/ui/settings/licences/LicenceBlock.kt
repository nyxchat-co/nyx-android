package com.nyx.nyxchat.ui.settings.licences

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
            trimmed.isEmpty() -> {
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
