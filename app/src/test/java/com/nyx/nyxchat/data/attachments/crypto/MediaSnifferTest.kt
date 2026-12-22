package com.nyx.nyxchat.data.attachments.crypto

import com.nyx.nyxchat.data.attachments.crypto.TestZip.DEFLATED
import com.nyx.nyxchat.data.attachments.crypto.TestZip.STORED
import com.nyx.nyxchat.data.attachments.crypto.TestZip.deflated
import com.nyx.nyxchat.data.attachments.crypto.TestZip.entry
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Unit tests for [MediaSniffer] (`docs/protocols/attachments.md`, "On the device"): the magic numbers, the ZIP containers,
 * the inline-rendering allowlist and the JPEG header walk the descriptor's thumbnail check relies on.
 */
class MediaSnifferTest {

    // magic numbers

    @Test
    fun `should recognise JPEG and PNG`() {
        assertEquals(SniffedType.JPEG, sniff(TestJpeg.header(640, 480)))
        assertEquals(SniffedType.PNG, sniff(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0x0D) + ascii("IHDR")))
    }

    @Test
    fun `should recognise WebP and GIF`() {
        assertEquals(SniffedType.WEBP, sniff(ascii("RIFF") + bytes(0x24, 0, 0, 0) + ascii("WEBPVP8 ")))
        assertEquals(SniffedType.GIF, sniff(ascii("GIF87a") + bytes(1, 0, 1, 0)))
        assertEquals(SniffedType.GIF, sniff(ascii("GIF89a") + bytes(1, 0, 1, 0)))
        assertEquals(SniffedType.UNKNOWN, sniff(ascii("RIFF") + bytes(0x24, 0, 0, 0) + ascii("WAVEfmt ")))
    }

    @Test
    fun `should recognise MP4 by its ftyp box and tell M4A and HEIF apart by the brand`() {
        assertEquals(SniffedType.MP4, sniff(ftyp("isom")))
        assertEquals(SniffedType.MP4, sniff(ftyp("mp42")))
        assertEquals(SniffedType.MP4, sniff(ftyp("avc1")))
        assertEquals(SniffedType.M4A, sniff(ftyp("M4A ")))
        assertEquals(SniffedType.HEIF, sniff(ftyp("heic")))
        assertEquals(SniffedType.HEIF, sniff(ftyp("mif1")))
        assertEquals(SniffedType.AVIF, sniff(ftyp("avif")))
        assertEquals(SniffedType.QUICKTIME, sniff(ftyp("qt  ")))
        assertEquals(SniffedType.UNKNOWN, sniff(ftyp("zzzz")))
    }

    @Test
    fun `should recognise PDF and ZIP`() {
        assertEquals(SniffedType.PDF, sniff(ascii("%PDF-1.7\n%âã")))
        assertEquals(SniffedType.ZIP, sniff(bytes(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00)))
        assertEquals(SniffedType.ZIP, sniff(bytes(0x50, 0x4B, 0x05, 0x06) + ByteArray(18)))
    }

    // ZIP containers

    @Test
    fun `should recognise ODF documents and EPUB by their stored mimetype entry`() {
        mapOf(
            ODT_TYPE to SniffedType.ODT,
            "application/vnd.oasis.opendocument.spreadsheet" to SniffedType.ODS,
            "application/vnd.oasis.opendocument.presentation" to SniffedType.ODP,
            "application/vnd.oasis.opendocument.graphics" to SniffedType.ODG,
            "application/epub+zip" to SniffedType.EPUB,
        ).forEach { (mimetype, expected) -> assertEquals(mimetype, expected, sniff(odf(mimetype))) }
    }

    @Test
    fun `should read the mimetype entry after an extra field`() {
        val timestamp = bytes(0x55, 0x54, 0x05, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00)
        val odt = entry("mimetype", ascii(ODT_TYPE), method = STORED, extra = timestamp) + entry("content.xml", deflated(300))

        assertEquals(SniffedType.ODT, sniff(odt))
    }

    @Test
    fun `should call a ZIP whose mimetype entry is unknown, deflated or cut off a ZIP`() {
        // Each of these keeps its manifest in META-INF/, which makes no Java archive here
        assertEquals(SniffedType.ZIP, sniff(odf("application/x-krita")))
        assertEquals(SniffedType.ZIP, sniff(odf("application/vnd.oasis.opendocument.text-template")))
        assertEquals(SniffedType.ZIP, sniff(odf("$ODT_TYPE\n")))
        assertEquals(SniffedType.ZIP, sniff(odf(ODT_TYPE, stored = false)))

        val odt = odf(ODT_TYPE)
        assertEquals(SniffedType.ZIP, MediaSniffer.sniff(odt, length = 30 + "mimetype".length + ODT_TYPE.length - 1))
    }

    @Test
    fun `should call an archive with an app's entries an APK behind a first mimetype entry`() {
        // Given apps whose first entry is named mimetype: deflated, stored with a type no ODF
        // document has, and stored with the ODF text type
        val deflatedFirst = entry("mimetype", ascii(ODT_TYPE), method = DEFLATED) + entry("AndroidManifest.xml", deflated(400)) + entry("classes.dex", deflated(900))
        val unknownFirst = entry("mimetype", ascii("application/x-krita"), method = STORED) + entry("META-INF/MANIFEST.MF", deflated(60)) + entry("classes.dex", deflated(900))
        val odtFirst = entry("mimetype", ascii(ODT_TYPE), method = STORED) + entry("content.xml", deflated(300)) + entry("AndroidManifest.xml", deflated(400))

        // When / Then
        assertEquals(SniffedType.APK, sniff(deflatedFirst))
        assertEquals(SniffedType.APK, sniff(unknownFirst))
        assertEquals(SniffedType.APK, sniff(odtFirst))
        assertFalse(MediaSniffer.matchesClaim(ODT_TYPE, sniff(odtFirst)))
        assertFalse(MediaSniffer.matchesClaim("application/zip", sniff(deflatedFirst)))
    }

    @Test
    fun `should count neither Java nor OPC entries behind a first mimetype entry`() {
        // ODF and EPUB keep their manifest in META-INF/, so behind a mimetype entry it names no
        // Java archive, and OPC entries name no Office document
        val java = entry("mimetype", ascii("application/java-archive"), method = STORED) + entry("META-INF/MANIFEST.MF", deflated(60)) + entry("com/nyx/Main.class", deflated(300))
        val opc = entry("mimetype", ascii("application/x-krita"), method = STORED) + entry("[Content_Types].xml", deflated(400)) + entry("word/document.xml", deflated(900))
        val odtWithOpc = entry("mimetype", ascii(ODT_TYPE), method = STORED) + entry("[Content_Types].xml", deflated(400)) + entry("META-INF/manifest.xml", deflated(200))
        val epub = entry("mimetype", ascii("application/epub+zip"), method = STORED) + entry("META-INF/container.xml", deflated(250)) + entry("OEBPS/content.opf", deflated(600))

        assertEquals(SniffedType.ZIP, sniff(java))
        assertEquals(SniffedType.ZIP, sniff(opc))
        assertEquals(SniffedType.ODT, sniff(odtWithOpc))
        assertEquals(SniffedType.EPUB, sniff(epub))
    }

    @Test
    fun `should recognise OOXML documents whichever part comes first`() {
        // Word: [Content_Types].xml first, sizes in the local headers
        val word = entry("[Content_Types].xml", deflated(400)) + entry("_rels/.rels", deflated(240)) + entry("word/document.xml", deflated(900))
        // LibreOffice: _rels/.rels first; java.util.zip puts the sizes in data descriptors
        val libreOffice = zipped("_rels/.rels", "docProps/core.xml", "docProps/app.xml", "word/document.xml", "word/styles.xml", "[Content_Types].xml")
        // openpyxl: docProps/ first, [Content_Types].xml last
        val openpyxl = zipped("docProps/app.xml", "docProps/core.xml", "xl/theme/theme1.xml", "xl/worksheets/sheet1.xml", "xl/workbook.xml", "_rels/.rels", "[Content_Types].xml")
        val slides = entry("[Content_Types].xml", deflated(700)) + entry("_rels/.rels", deflated(240)) + entry("ppt/presentation.xml", deflated(600))

        assertEquals(SniffedType.DOCX, sniff(word))
        assertEquals(SniffedType.DOCX, sniff(libreOffice))
        assertEquals(SniffedType.XLSX, sniff(openpyxl))
        assertEquals(SniffedType.PPTX, sniff(slides))
    }

    @Test
    fun `should call an OPC package whose head names no part a generic OOXML document`() {
        val docx = entry("[Content_Types].xml", deflated(400)) + entry("docProps/thumbnail.jpeg", ByteArray(MediaSniffer.HEAD_SIZE), method = STORED) + entry("word/document.xml", deflated(900))

        assertEquals(SniffedType.OOXML, sniff(docx))
    }

    @Test
    fun `should follow a ZIP64 size to the next header`() {
        val docx = entry("[Content_Types].xml", deflated(400), compressedSize = 0xFFFF_FFFFL) + entry("word/document.xml", deflated(900))

        assertEquals(SniffedType.DOCX, sniff(docx))
    }

    @Test
    fun `should call an archive of code an APK or a JAR whatever else it holds`() {
        assertEquals(SniffedType.APK, sniff(zipped("AndroidManifest.xml", "classes.dex", "resources.arsc")))
        assertEquals(SniffedType.APK, sniff(zipped("META-INF/MANIFEST.MF", "META-INF/CERT.RSA", "AndroidManifest.xml")))
        assertEquals(SniffedType.APK, sniff(zipped("res/layout/main.xml", "classes2.dex")))
        assertEquals(SniffedType.APK, sniff(zipped("[Content_Types].xml", "AndroidManifest.xml", "word/document.xml")))
        assertEquals(SniffedType.JAR, sniff(zipped("META-INF/MANIFEST.MF", "com/nyx/Main.class")))
        assertEquals(SniffedType.JAR, sniff(zipped("[Content_Types].xml", "META-INF/MANIFEST.MF", "xl/workbook.xml")))
    }

    @Test
    fun `should keep any other ZIP a ZIP`() {
        assertEquals(SniffedType.ZIP, sniff(zipped("photos/beach.jpg", "notes.txt")))
        // a folder named word, with nothing of an OPC package
        assertEquals(SniffedType.ZIP, sniff(zipped("word/notes.txt", "word/draft.txt")))
        // part folders that disagree
        assertEquals(SniffedType.ZIP, sniff(zipped("[Content_Types].xml", "word/document.xml", "xl/workbook.xml")))
        // names that only look like an app's
        assertEquals(SniffedType.ZIP, sniff(zipped("classesX.dex", "assets/classes.dex", "AndroidManifest.xml.bak")))
        assertEquals(SniffedType.ZIP, sniff(bytes(0x50, 0x4B, 0x05, 0x06) + ByteArray(18)))
    }

    @Test
    fun `should classify a package by the names it shows in its head`() {
        // An APK can name [Content_Types].xml first and keep its own entries past the head. The
        // sniff then says OOXML; the allowlist of claimed types in the attachments protocol is what keeps it from other apps.
        val disguised = entry("[Content_Types].xml", deflated(400)) + entry("assets/padding.bin", ByteArray(MediaSniffer.HEAD_SIZE), method = STORED) + entry("AndroidManifest.xml", deflated(900)) + entry("classes.dex", deflated(900))
        // A first mimetype entry hides it the same way
        val asOdt = entry("mimetype", ascii(ODT_TYPE), method = STORED) + entry("assets/padding.bin", ByteArray(MediaSniffer.HEAD_SIZE), method = STORED) + entry("classes.dex", deflated(900))

        assertEquals(SniffedType.OOXML, sniff(disguised))
        assertEquals(SniffedType.ODT, sniff(asOdt))
    }

    @Test
    fun `should stop at a cut-off or malformed header without reading past the head`() {
        val archives = listOf(
            odf(ODT_TYPE),
            zipped("_rels/.rels", "word/document.xml", "[Content_Types].xml"),
            entry("[Content_Types].xml", deflated(400)) + entry("xl/workbook.xml", deflated(400)),
            zipped("AndroidManifest.xml", "classes.dex"),
            entry("mimetype", ascii(ODT_TYPE), method = STORED, extra = bytes(0x55, 0x54, 0x01, 0x00, 0x00)),
        )
        archives.forEach { archive ->
            (TestZip.LOCAL_SIGNATURE.size..archive.size).forEach { length ->
                assertTrue("$length of ${archive.size}", MediaSniffer.sniff(archive, length) in ZIP_TYPES)
            }
        }

        val endlessName = entry("[Content_Types].xml", deflated(40)).also {
            it[26] = 0xFF.toByte()
            it[27] = 0xFF.toByte()
        }
        assertEquals(SniffedType.ZIP, sniff(endlessName))
        val endlessData = entry("[Content_Types].xml", deflated(40), compressedSize = 0x7FFF_FFFFL) + entry("word/document.xml", deflated(40))
        assertEquals(SniffedType.OOXML, sniff(endlessData))
        val endlessExtra = entry("_rels/.rels", deflated(40)).also {
            it[28] = 0xFF.toByte()
            it[29] = 0xFF.toByte()
        }
        assertEquals(SniffedType.OOXML, sniff(endlessExtra))
    }

    @Test
    fun `should recognise HTML however it is dressed`() {
        listOf(
            "<!DOCTYPE html><html>",
            "<!doctype HTML>",
            "   \n\t<html lang=\"en\">",
            "<HEAD>",
            "<script>alert(1)</script>",
            "<iframe src=x>",
            "<body onload=x>",
            "<!-- hi -->",
            "<a href=x>",
            "<p>",
        ).forEach { assertEquals(it, SniffedType.HTML, sniff(ascii(it))) }
        assertEquals(SniffedType.HTML, sniff(bytes(0xEF, 0xBB, 0xBF) + ascii("<html>")))
    }

    @Test
    fun `should recognise SVG and XML`() {
        assertEquals(SniffedType.SVG, sniff(ascii("<svg xmlns=\"http://www.w3.org/2000/svg\">")))
        assertEquals(SniffedType.SVG, sniff(ascii("<?xml version=\"1.0\"?>\n<!-- x -->\n<svg width=\"1\">")))
        assertEquals(SniffedType.SVG, sniff(ascii("<!DOCTYPE svg PUBLIC \"-//W3C//DTD SVG 1.1//EN\">")))
        assertEquals(SniffedType.XML, sniff(ascii("<?xml version='1.0'?><note/>")))
    }

    @Test
    fun `should call plain text text and binary noise unknown`() {
        assertEquals(SniffedType.TEXT, sniff(ascii("Meeting notes\r\n- item one\n")))
        assertEquals(SniffedType.TEXT, sniff("Белешке о састанку".toByteArray(Charsets.UTF_8)))
        assertEquals(SniffedType.UNKNOWN, sniff(bytes(0x00, 0x01, 0x02, 0x03)))
        assertEquals(SniffedType.UNKNOWN, sniff(ascii("almost text") + bytes(0x1C)))
        // ESC is not a binary byte: text with terminal colours is still text
        assertEquals(SniffedType.TEXT, sniff(ascii("coloured ") + bytes(0x1B) + ascii("[31mred")))
        assertEquals(SniffedType.UNKNOWN, sniff(ByteArray(0)))
    }

    @Test
    fun `should not guess at UTF-16 text`() {
        assertEquals(SniffedType.UNKNOWN, sniff(bytes(0xFF, 0xFE) + "<html>".toByteArray(Charsets.UTF_16LE)))
        assertEquals(SniffedType.UNKNOWN, sniff(bytes(0xFE, 0xFF) + "<html>".toByteArray(Charsets.UTF_16BE)))
    }

    @Test
    fun `should go by the first bytes of a polyglot`() {
        assertEquals(SniffedType.JPEG, sniff(TestJpeg.header(10, 10) + bytes(0x50, 0x4B, 0x03, 0x04)))
        assertEquals(SniffedType.PDF, sniff(ascii("%PDF-1.4\n<html><script>")))
    }

    @Test
    fun `should sniff only the first bytes it is given`() {
        val head = ascii("plain words ") + bytes(0x00)

        assertEquals(SniffedType.TEXT, MediaSniffer.sniff(head, length = head.size - 1))
        assertEquals(SniffedType.UNKNOWN, MediaSniffer.sniff(head))
    }

    // the inline allowlist

    @Test
    fun `should render inline only the images whose claim matches their bytes`() {
        listOf(
            Triple("image/jpeg", SniffedType.JPEG, true),
            Triple("image/png", SniffedType.PNG, true),
            Triple("image/gif", SniffedType.GIF, true),
            Triple("image/webp", SniffedType.WEBP, true),
            Triple("image/apng", SniffedType.PNG, true),
            Triple("image/png", SniffedType.JPEG, false),
            Triple("image/jpeg", SniffedType.PNG, false),
            Triple("image/jpeg", SniffedType.GIF, false),
            Triple("image/gif", SniffedType.WEBP, false),
            Triple("image/webp", SniffedType.GIF, false),
            Triple("image/apng", SniffedType.JPEG, false),
            Triple("image/apng", SniffedType.GIF, false),
            Triple("image/heif", SniffedType.HEIF, false),
            Triple("image/avif", SniffedType.AVIF, false),
            Triple("image/jpeg", SniffedType.HEIF, false),
        ).forEach { (claim, sniffed, fits) ->
            assertEquals("$claim as $sniffed", fits, MediaSniffer.fitsKind(AttachmentKind.IMAGE, claim, sniffed))
        }
    }

    @Test
    fun `should refuse SVG and HTML as images whatever they claim`() {
        val svg = sniff(ascii("<svg onload=\"alert(1)\">"))
        val html = sniff(ascii("<html><img src=x onerror=alert(1)>"))

        listOf("image/jpeg", "image/png", "image/svg+xml").forEach { claim ->
            assertFalse(MediaSniffer.fitsKind(AttachmentKind.IMAGE, claim, svg))
            assertFalse(MediaSniffer.fitsKind(AttachmentKind.IMAGE, claim, html))
        }
    }

    @Test
    fun `should accept MP4 video and voice and keep audio-only MP4 out of video`() {
        assertTrue(MediaSniffer.fitsKind(AttachmentKind.VIDEO, "video/mp4", SniffedType.MP4))
        assertTrue(MediaSniffer.fitsKind(AttachmentKind.VOICE, "audio/mp4", SniffedType.MP4))
        assertTrue(MediaSniffer.fitsKind(AttachmentKind.VOICE, "audio/mp4", SniffedType.M4A))

        assertFalse(MediaSniffer.fitsKind(AttachmentKind.VIDEO, "video/mp4", SniffedType.M4A))
        assertFalse(MediaSniffer.fitsKind(AttachmentKind.VIDEO, "video/mp4", SniffedType.HEIF))
        assertFalse(MediaSniffer.fitsKind(AttachmentKind.VIDEO, "video/mp4", SniffedType.QUICKTIME))
        assertFalse(MediaSniffer.fitsKind(AttachmentKind.VIDEO, "audio/mp4", SniffedType.MP4))
        assertFalse(MediaSniffer.fitsKind(AttachmentKind.VOICE, "audio/mp4", SniffedType.JPEG))
    }

    @Test
    fun `should leave a file a file and report whether its claim matches`() {
        assertTrue(MediaSniffer.fitsKind(AttachmentKind.FILE, "application/pdf", SniffedType.ZIP))

        assertTrue(MediaSniffer.matchesClaim("application/pdf", SniffedType.PDF))
        assertTrue(MediaSniffer.matchesClaim("text/plain", SniffedType.TEXT))
        assertFalse(MediaSniffer.matchesClaim("application/pdf", SniffedType.ZIP))
        assertFalse(MediaSniffer.matchesClaim("text/plain", SniffedType.HTML))
        assertFalse(MediaSniffer.matchesClaim("application/octet-stream", SniffedType.UNKNOWN))
    }

    @Test
    fun `should confirm an honest office document's claim`() {
        val word = sniff(zipped("[Content_Types].xml", "_rels/.rels", "word/document.xml"))
        val odt = sniff(odf(ODT_TYPE))

        assertTrue(MediaSniffer.matchesClaim(DOCX_TYPE, word))
        assertTrue(MediaSniffer.matchesClaim(ODT_TYPE, odt))
        assertTrue(MediaSniffer.matchesClaim(XLSX_TYPE, SniffedType.XLSX))
        assertTrue(MediaSniffer.matchesClaim(PPTX_TYPE, SniffedType.PPTX))
        assertTrue(MediaSniffer.matchesClaim("application/epub+zip", SniffedType.EPUB))
    }

    @Test
    fun `should confirm an office claim only for its own type`() {
        val docm = "application/vnd.ms-word.document.macroEnabled.12"
        val dotx = "application/vnd.openxmlformats-officedocument.wordprocessingml.template"

        listOf(XLSX_TYPE, PPTX_TYPE, docm, dotx, ODT_TYPE, "application/zip").forEach { assertFalse(it, MediaSniffer.matchesClaim(it, SniffedType.DOCX)) }
        listOf(DOCX_TYPE, XLSX_TYPE, PPTX_TYPE).forEach { assertTrue(it, MediaSniffer.matchesClaim(it, SniffedType.OOXML)) }
        listOf(docm, dotx, ODT_TYPE, "application/zip", SniffedType.OOXML.mediaType).forEach { assertFalse(it, MediaSniffer.matchesClaim(it, SniffedType.OOXML)) }
        listOf(DOCX_TYPE, "application/vnd.oasis.opendocument.spreadsheet", "application/zip").forEach { assertFalse(it, MediaSniffer.matchesClaim(it, SniffedType.ODT)) }
    }

    @Test
    fun `should not confirm an office claim for a plain ZIP, an ODF document or an app`() {
        val plain = sniff(zipped("photos/beach.jpg", "notes.txt"))
        val odt = sniff(odf(ODT_TYPE))
        val apk = sniff(zipped("[Content_Types].xml", "AndroidManifest.xml", "classes.dex"))

        listOf(plain, odt, apk).forEach { assertFalse("$it", MediaSniffer.matchesClaim(DOCX_TYPE, it)) }
        assertTrue(MediaSniffer.matchesClaim("application/zip", plain))
        assertFalse(MediaSniffer.matchesClaim("application/zip", apk))
        assertTrue(MediaSniffer.matchesClaim("application/vnd.android.package-archive", apk))
    }

    @Test
    fun `should confirm HEIC for HEIF bytes and audio for an MP4 brand`() {
        assertTrue(MediaSniffer.matchesClaim("image/heic", sniff(ftyp("heic"))))
        assertTrue(MediaSniffer.matchesClaim("image/heic", sniff(ftyp("mif1"))))
        assertTrue(MediaSniffer.matchesClaim("image/heif", SniffedType.HEIF))
        assertFalse(MediaSniffer.matchesClaim("image/jpeg", SniffedType.HEIF))

        assertTrue(MediaSniffer.matchesClaim("audio/mp4", sniff(ftyp("mp42"))))
        assertTrue(MediaSniffer.matchesClaim("audio/mp4", sniff(ftyp("isom"))))
        assertTrue(MediaSniffer.matchesClaim("video/mp4", SniffedType.MP4))
        assertFalse(MediaSniffer.matchesClaim("video/mp4", SniffedType.M4A))
        assertFalse(MediaSniffer.matchesClaim("audio/mp4", SniffedType.QUICKTIME))
    }

    // JPEG headers

    @Test
    fun `should read the frame size of a baseline JPEG`() {
        val frame = MediaSniffer.jpegFrame(TestJpeg.header(width = 128, height = 96))

        assertEquals(JpegFrame(width = 128, height = 96, baseline = true), frame)
    }

    @Test
    fun `should report a progressive JPEG as not baseline`() {
        assertEquals(JpegFrame(width = 64, height = 64, baseline = false), MediaSniffer.jpegFrame(TestJpeg.header(64, 64, sofMarker = 0xC2)))
    }

    @Test
    fun `should find no frame in a damaged or frameless JPEG`() {
        val good = TestJpeg.header(10, 10)

        assertNull(MediaSniffer.jpegFrame(ByteArray(0)))
        assertNull(MediaSniffer.jpegFrame(ascii("<svg>")))
        assertNull(MediaSniffer.jpegFrame(good.copyOf(good.indexOfSof() + 4)))
        assertNull(MediaSniffer.jpegFrame(TestJpeg.header(10, 10, withFrame = false)))
        assertNull(MediaSniffer.jpegFrame(bytes(0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x01)))
        assertNull(MediaSniffer.jpegFrame(bytes(0xFF, 0xD8, 0xFF, 0xE0, 0xFF, 0xFF)))
        assertNull(MediaSniffer.jpegFrame(bytes(0xFF, 0xD8, 0xFF, 0xD9)))
    }

    private fun ByteArray.indexOfSof(): Int = (0 until size - 1).first { this[it] == 0xFF.toByte() && this[it + 1] == 0xC0.toByte() }

    private fun sniff(head: ByteArray) = MediaSniffer.sniff(head)

    private fun ftyp(brand: String) = bytes(0, 0, 0, 0x18) + ascii("ftyp") + ascii(brand) + bytes(0, 0, 2, 0) + ascii(brand) + ascii("mp41")

    private fun ascii(text: String) = text.toByteArray(Charsets.ISO_8859_1)

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    /** An archive as `java.util.zip` writes it: deflated entries, with their sizes in data descriptors. */
    private fun zipped(vararg names: String): ByteArray = zip(names.map { it to ascii("<?xml version=\"1.0\"?><part name=\"$it\"/>") }, stored = emptySet())

    /** An ODF document whose first entry `mimetype` holds [mimetype], stored unless [stored] is false. */
    private fun odf(mimetype: String, stored: Boolean = true): ByteArray {
        val entries = listOf("mimetype" to ascii(mimetype), "content.xml" to ascii("<office:document-content/>"), "META-INF/manifest.xml" to ascii("<manifest:manifest/>"))
        return zip(entries, stored = if (stored) setOf("mimetype") else emptySet())
    }

    private fun zip(entries: List<Pair<String, ByteArray>>, stored: Set<String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, data) ->
                val entry = ZipEntry(name)
                if (name in stored) {
                    entry.method = ZipEntry.STORED
                    entry.size = data.size.toLong()
                    entry.compressedSize = data.size.toLong()
                    entry.crc = CRC32().apply { update(data) }.value
                }
                zip.putNextEntry(entry)
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private companion object {
        const val ODT_TYPE = "application/vnd.oasis.opendocument.text"
        const val DOCX_TYPE = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        const val XLSX_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        const val PPTX_TYPE = "application/vnd.openxmlformats-officedocument.presentationml.presentation"

        val ZIP_TYPES = setOf(
            SniffedType.ZIP, SniffedType.DOCX, SniffedType.XLSX, SniffedType.PPTX, SniffedType.OOXML, SniffedType.ODT, SniffedType.ODS,
            SniffedType.ODP, SniffedType.ODG, SniffedType.EPUB, SniffedType.APK, SniffedType.JAR,
        )
    }
}
