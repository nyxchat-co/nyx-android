package com.nyx.nyxchat.data.attachments.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Unit tests for [FilenameSanitizer] (`docs/protocols/attachments.md`, "Descriptor: `navia-media/1.0/attachment`"): every class of character the
 * section removes or replaces, the trimming, the reserved names and the truncation.
 */
class FilenameSanitizerTest {

    // step 2: invisible and control characters

    @Test
    fun `should remove the right-to-left override that disguises an executable`() {
        // "invoice<RLO>fdp.exe" renders as "invoiceexe.pdf"
        assertEquals("invoicefdp.exe", sanitize("invoice\u202Efdp.exe"))
    }

    @Test
    fun `should remove every bidi control`() {
        val bidi = listOf(0x061C, 0x200E, 0x200F, 0x202A, 0x202B, 0x202C, 0x202D, 0x202E, 0x2066, 0x2067, 0x2068, 0x2069)
        bidi.forEach { assertEquals("U+%04X".format(it), "ab.pdf", sanitize("a${cp(it)}b.pdf")) }
    }

    @Test
    fun `should remove zero-width characters`() {
        listOf(0x200B, 0x200C, 0x200D, 0x2060, 0xFEFF).forEach {
            assertEquals("U+%04X".format(it), "report.pdf", sanitize("rep${cp(it)}ort.pdf"))
        }
    }

    @Test
    fun `should remove NUL and the C0 and C1 controls`() {
        assertEquals("abcdefg.txt", sanitize("a\u0000b\u0007c\u001Fd\u007Fe\u0085f\u009Fg.txt"))
        assertEquals("ab.txt", sanitize("a\r\n\tb.txt"))
    }

    @Test
    fun `should remove the separators, interlinear annotations and the Mongolian vowel separator`() {
        listOf(0x2028, 0x2029, 0xFFF9, 0xFFFA, 0xFFFB, 0x180E).forEach {
            assertEquals("U+%04X".format(it), "ab", sanitize("a${cp(it)}b"))
        }
    }

    @Test
    fun `should remove tag characters, Hangul fillers and variation selectors`() {
        val removed = listOf(0xE0001, 0xE0020, 0xE0041, 0xE007F, 0x115F, 0x1160, 0x3164, 0xFFA0, 0xFE00, 0xFE0F, 0xE0100, 0xE01EF, 0x00AD, 0x034F, 0x17B4, 0x180B)
        removed.forEach { assertEquals("U+%04X".format(it), "photo.jpg", sanitize("pho${cp(it)}to.jpg")) }
    }

    @Test
    fun `should keep ordinary letters from every script`() {
        assertEquals("Извештај 2026.pdf", sanitize("Извештај 2026.pdf"))
        assertEquals("تقرير.pdf", sanitize("تقرير.pdf"))
        assertEquals("報告書.pdf", sanitize("報告書.pdf"))
        assertEquals("😀 notes.txt", sanitize("😀 notes.txt"))
    }

    // step 1: NFC

    @Test
    fun `should normalise to NFC`() {
        assertEquals("\u00E9t\u00E9.txt", sanitize("e\u0301te\u0301.txt"))
    }

    @Test
    fun `should leave NFC text even when a removed character sat between a letter and its mark`() {
        assertEquals("\u00E9.txt", sanitize("e\u200B\u0301.txt"))
    }

    // step 3: separators and reserved punctuation

    @Test
    fun `should replace path separators and the reserved punctuation with underscores`() {
        assertEquals("a_b_c_d_e_f_g_h_i_j", sanitize("a/b\\c:d*e?f\"g<h>i|j"))
    }

    @Test
    fun `should never leave a path traversal`() {
        assertEquals("_.._etc_passwd", sanitize("../../etc/passwd"))
        assertEquals("_.._Windows_System32_drivers", sanitize("..\\..\\Windows\\System32\\drivers"))
        assertEquals("_etc_passwd", sanitize("/etc/passwd"))
        assertEquals("C__boot.ini", sanitize("C:\\boot.ini"))
        listOf("..", ".", "../", "./..").forEach { assertFalse(it, sanitize(it).contains('/')) }
    }

    // step 4: trimming

    @Test
    fun `should trim whitespace and dots from both ends`() {
        assertEquals("hidden.txt", sanitize("  .hidden.txt. . "))
        assertEquals("name", sanitize("\u00A0\u2003name\u3000"))
        assertEquals("a . b", sanitize("...a . b..."))
    }

    // step 5: empty and reserved names

    @Test
    fun `should name an empty result file`() {
        listOf("", "   ", "...", ". . .", "\u202E\u200B", "\u0000").forEach { assertEquals("'$it'", "file", sanitize(it)) }
    }

    @Test
    fun `should replace a Windows reserved stem in any case`() {
        assertEquals("file", sanitize("CON"))
        assertEquals("file", sanitize("prn"))
        assertEquals("file.txt", sanitize("con.txt"))
        assertEquals("file.txt", sanitize("Aux.txt"))
        assertEquals("file.doc", sanitize("Lpt9.doc"))
        assertEquals("file", sanitize("COM1"))
        assertEquals("file.tar.gz", sanitize("nul.tar.gz"))
        assertEquals("file.txt", sanitize("CON .txt"))
        assertEquals("file.txt", sanitize("CO\u200BN.txt"))
    }

    @Test
    fun `should keep names that only start like a reserved name`() {
        listOf("COM10.txt", "CONSOLE.txt", "LPT.txt", "NULL", "mycon.txt", "COM0.txt").forEach { assertEquals(it, sanitize(it)) }
    }

    // step 6: truncation

    @Test
    fun `should truncate a long stem and keep a short extension`() {
        val result = sanitize("a".repeat(300) + ".pdf")

        assertEquals("a".repeat(124) + ".pdf", result)
        assertEquals(128, result.codePointCount(0, result.length))
    }

    @Test
    fun `should truncate the whole name when the extension is longer than sixteen characters`() {
        val result = sanitize("a".repeat(200) + "." + "x".repeat(17))

        assertEquals("a".repeat(128), result)
    }

    @Test
    fun `should keep an extension of exactly sixteen characters`() {
        val result = sanitize("a".repeat(200) + "." + "x".repeat(16))

        assertEquals("a".repeat(111) + "." + "x".repeat(16), result)
    }

    @Test
    fun `should keep a name without an extension to 128 code points`() {
        assertEquals("b".repeat(128), sanitize("b".repeat(300)))
    }

    @Test
    fun `should hold the 255-byte limit for multi-byte names`() {
        val accented = sanitize("\u00E9".repeat(200) + ".pdf")
        assertEquals("\u00E9".repeat(124) + ".pdf", accented)
        assertTrue(accented.toByteArray(Charsets.UTF_8).size <= 255)

        val emoji = sanitize("😀".repeat(100) + ".txt")
        assertEquals("😀".repeat(62) + ".txt", emoji)
        assertEquals(252, emoji.toByteArray(Charsets.UTF_8).size)
    }

    @Test
    fun `should never split a surrogate pair when truncating`() {
        val result = sanitize("x" + "😀".repeat(200))

        assertFalse(Character.isHighSurrogate(result.last()))
        assertTrue(result.toByteArray(Charsets.UTF_8).size <= 255)
    }

    @Test
    fun `should not end the truncated stem in whitespace or a dot`() {
        val result = sanitize("a".repeat(123) + " " + "b".repeat(50) + ".pdf")

        assertEquals("a".repeat(123) + ".pdf", result)
    }

    @Test
    fun `should replace a reserved stem that the truncation leaves behind`() {
        // The stem is "AUX", the spaces and "y" until the cut drops "y" and the trim drops the spaces.
        assertEquals("file", sanitize("AUX" + " ".repeat(130) + "y"))
        assertEquals("file.pdf", sanitize("NUL" + " ".repeat(130) + "z.pdf"))
        assertEquals("file.gz", sanitize("aux" + " ".repeat(130) + "y.tar.gz"))
        assertEquals("file.txt", sanitize("AUX" + " ".repeat(200) + "x.txt"))
        assertEquals("file", sanitize("CON" + " ".repeat(200) + "x"))
        assertEquals("file.txt", sanitize("PRN" + " ".repeat(130) + "y.txt"))
    }

    @Test
    fun `should replace a reserved stem before truncating, so a name at the limit stays within it`() {
        // "file" is one code point longer than "AUX": replaced after the cut, this would be 129.
        val result = sanitize("AUX." + "x".repeat(124))

        assertEquals("file." + "x".repeat(123), result)
        assertEquals(128, result.codePointCount(0, result.length))
    }

    // properties

    @Test
    fun `should return the same name when run on its own output`() {
        corpus().forEach { name ->
            val once = sanitize(name)
            assertEquals("'$name'", once, sanitize(once))
        }
    }

    @Test
    fun `should always produce a short, visible, separator-free name`() {
        corpus().forEach { name ->
            val result = sanitize(name)
            assertTrue("'$name' -> empty", result.isNotEmpty())
            assertTrue("'$name' -> too many code points", result.codePointCount(0, result.length) <= 128)
            assertTrue("'$name' -> too many bytes", result.toByteArray(Charsets.UTF_8).size <= 255)
            assertTrue("'$name' -> forbidden character", result.none { it in "/\\:*?\"<>|" })
            assertTrue("'$name' -> invisible character", result.codePoints().noneMatch { isInvisible(it) })
            assertFalse("'$name' -> trimmable end", result.first().isWhitespace() || result.first() == '.')
            assertFalse("'$name' -> trimmable end", result.last().isWhitespace() || result.last() == '.')
        }
    }

    private fun sanitize(name: String) = FilenameSanitizer.sanitize(name)

    private fun cp(codePoint: Int) = String(Character.toChars(codePoint))

    private fun isInvisible(codePoint: Int): Boolean = when (Character.getType(codePoint)) {
        Character.CONTROL.toInt(), Character.FORMAT.toInt(), Character.LINE_SEPARATOR.toInt(), Character.PARAGRAPH_SEPARATOR.toInt() -> true
        else -> codePoint in 0xFE00..0xFE0F || codePoint in 0xE0000..0xE0FFF || codePoint in listOf(0x115F, 0x1160, 0x3164, 0xFFA0, 0x034F)
    }

    /** Hand-picked names plus random strings drawn from the characters the rules care about. */
    private fun corpus(): List<String> {
        val pool = listOf(
            "a", "Z", "é", "e", "\u0301", ".", " ", "\u00A0", "/", "\\", ":", "*", "?", "\"", "<", ">", "|", "\u0000", "\u202E",
            "\u200B", "\uFEFF", "\u2028", "😀", "\uDB40\uDC41", "\u3164", "\uFE0F", "CON", "lpt1", "-", "_",
        )
        val random = Random(4_4)
        val generated = List(400) { (0 until random.nextInt(0, 160)).joinToString("") { pool[random.nextInt(pool.size)] } }
        return generated + listOf(
            "invoice\u202Efdp.exe",
            "../../etc/passwd",
            "CON.txt",
            " . ",
            "a".repeat(300) + ".pdf",
            "😀".repeat(100),
            "a".repeat(123) + " " + "b".repeat(50) + ".pdf",
            "x" + "\u00E9".repeat(140) + ".docx",
            "AUX" + " ".repeat(130) + "y",
            "NUL" + " ".repeat(130) + "z.pdf",
            "aux" + " ".repeat(130) + "y.tar.gz",
            "AUX" + " ".repeat(200) + "x.txt",
            "CON" + " ".repeat(200) + "x",
            "AUX." + "x".repeat(124),
            "LPT1" + ".".repeat(140) + "y.doc",
        )
    }
}
