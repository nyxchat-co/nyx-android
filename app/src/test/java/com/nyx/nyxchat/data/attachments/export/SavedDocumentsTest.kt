package com.nyx.nyxchat.data.attachments.export

import com.nyx.nyxchat.data.attachments.crypto.FilenameSanitizer
import com.nyx.nyxchat.data.attachments.crypto.SniffedType
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.SaveDocument
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The document "Save to device" creates (`docs/protocols/attachments.md`, "Descriptor: `navia-media/1.0/attachment`"): the
 * sanitised stem with the extension and the type of what the bytes are, `.bin` and
 * `application/octet-stream` for a type off the gateway's list, every extension the sender put
 * at the end of the name stripped, and a name that already says its type kept as sent.
 */
class SavedDocumentsTest {

    // Claimed and sniffed agree

    @Test
    fun `should keep the name and the type when the bytes are what the name and the claim say`() {
        assertEquals(SaveDocument("report.pdf", PDF), file("report.pdf", PDF, SniffedType.PDF))
        assertEquals(SaveDocument("notes.txt", TEXT), file("notes.txt", TEXT, SniffedType.TEXT))
        assertEquals(SaveDocument("Slides.pptx", PPTX), file("Slides.pptx", PPTX, SniffedType.PPTX))
        assertEquals(SaveDocument("Budget.ods", ODS), file("Budget.ods", ODS, SniffedType.ODS))
        assertEquals(SaveDocument("photos.zip", ZIP), file("photos.zip", ZIP, SniffedType.ZIP))
        assertEquals(SaveDocument("Novel.epub", EPUB), file("Novel.epub", EPUB, SniffedType.EPUB))
        // An OPC package whose head shows no part folder still confirms the OOXML type it claims
        assertEquals(SaveDocument("letter.docx", DOCX), file("letter.docx", DOCX, SniffedType.OOXML))
    }

    @Test
    fun `should keep a dot inside the name that is no type's extension`() {
        assertEquals(SaveDocument("minutes.v2.pdf", PDF), file("minutes.v2.pdf", PDF, SniffedType.PDF))
        assertEquals(SaveDocument("John.Smith.CV.pdf", PDF), file("John.Smith.CV.pdf", PDF, SniffedType.PDF))
        assertEquals(SaveDocument("Meeting 10.30.txt", TEXT), file("Meeting 10.30", TEXT, SniffedType.TEXT))
        assertEquals(SaveDocument("www.example.com.pdf", PDF), file("www.example.com.pdf", PDF, SniffedType.PDF))
    }

    // Claimed and sniffed differ

    @Test
    fun `should take the sniffed type's extension and type when the bytes are not what the name says`() {
        assertEquals(SaveDocument("report.zip", ZIP), file("report.pdf", PDF, SniffedType.ZIP))
        assertEquals(SaveDocument("scan.png", PNG), file("scan.jpg", JPEG, SniffedType.PNG))
        assertEquals(SaveDocument("data.txt", TEXT), file("data.csv", "text/csv", SniffedType.TEXT))
        assertEquals(SaveDocument("report.pdf", PDF), file("report.qqq", "application/octet-stream", SniffedType.PDF))
    }

    @Test
    fun `should save what is off the gateway's list as bin, of no type, even when it claims what it is`() {
        assertEquals(SaveDocument("invoice.bin", OCTET), file("invoice.pdf", PDF, SniffedType.HTML))
        assertEquals(SaveDocument("page.bin", OCTET), file("page.html", "text/html", SniffedType.HTML))
        assertEquals(SaveDocument("logo.bin", OCTET), file("logo.svg", "image/svg+xml", SniffedType.SVG))
        assertEquals(SaveDocument("feed.bin", OCTET), file("feed.xml", "application/xml", SniffedType.XML))
        assertEquals(SaveDocument("app.bin", OCTET), file("app.apk", "application/vnd.android.package-archive", SniffedType.APK))
        assertEquals(SaveDocument("tool.bin", OCTET), file("tool.jar", "application/java-archive", SniffedType.JAR))
        assertEquals(SaveDocument("party.bin", OCTET), file("party.gif", "image/gif", SniffedType.GIF))
        assertEquals(SaveDocument("sticker.bin", OCTET), file("sticker.webp", "image/webp", SniffedType.WEBP))
        assertEquals(SaveDocument("IMG_0001.bin", OCTET), file("IMG_0001.HEIC", "image/heic", SniffedType.HEIF))
        assertEquals(SaveDocument("cat.bin", OCTET), file("cat.avif", "image/avif", SniffedType.AVIF))
        assertEquals(SaveDocument("clip.bin", OCTET), file("clip.mov", "video/quicktime", SniffedType.QUICKTIME))
        assertEquals(SaveDocument("package.bin", OCTET), file("package.zip", ZIP, SniffedType.OOXML))
        assertEquals(SaveDocument("legacy.bin", OCTET), file("legacy.doc", "application/msword", SniffedType.UNKNOWN))
    }

    // The sender's extensions

    @Test
    fun `should strip every extension the sender put at the end of the name`() {
        // A double extension: the ZIP lands as a ZIP, unknown bytes as bin
        assertEquals(SaveDocument("report.zip", ZIP), file("report.pdf.exe", PDF, SniffedType.ZIP))
        assertEquals(SaveDocument("report.bin", OCTET), file("report.pdf.exe", PDF, SniffedType.UNKNOWN))
        // The type's own extension after a borrowed one
        assertEquals(SaveDocument("report.pdf", PDF), file("report.exe.pdf", PDF, SniffedType.PDF))
        assertEquals(SaveDocument("archive.bin", OCTET), file("archive.tar.gz", "application/gzip", SniffedType.UNKNOWN))
        // Spaces and dots between them do not hide one
        assertEquals(SaveDocument("report.zip", ZIP), file("report.pdf .exe", PDF, SniffedType.ZIP))
        assertEquals(SaveDocument("report.zip", ZIP), file("report.pdf..exe", PDF, SniffedType.ZIP))
        // An extension of no known type at the end does not shield a known one before it
        assertEquals(SaveDocument("report.zip", ZIP), file("report.pdf.qqq", PDF, SniffedType.ZIP))
        // A bidi trick is gone with the sanitiser, and what is left is stripped the same way
        assertEquals(SaveDocument("invoicefdp.bin", OCTET), file("invoice‮fdp.exe", PDF, SniffedType.UNKNOWN))
    }

    @Test
    fun `should read extensions in any case, and keep the sender's own when it says the type`() {
        assertEquals(SaveDocument("REPORT.PDF", PDF), file("REPORT.PDF", PDF, SniffedType.PDF))
        assertEquals(SaveDocument("IMG_0001.JPG", JPEG), file("IMG_0001.JPG", JPEG, SniffedType.JPEG))
        assertEquals(SaveDocument("photo.jpeg", JPEG), file("photo.jpeg", JPEG, SniffedType.JPEG))
        assertEquals(SaveDocument("REPORT.zip", ZIP), file("REPORT.PDF", PDF, SniffedType.ZIP))
        assertEquals(SaveDocument("Report.zip", ZIP), file("Report.PDF.EXE", PDF, SniffedType.ZIP))
        assertEquals(SaveDocument("Report.pdf", PDF), file("Report.EXE.PDF", PDF, SniffedType.PDF))
        assertEquals(SaveDocument("dump.BIN", OCTET), file("dump.BIN", OCTET, SniffedType.UNKNOWN))
    }

    @Test
    fun `should keep the first part of a name made of extensions only, which the sanitiser leaves as its stem`() {
        // The sanitiser trims the leading dot, so ".pdf.exe" arrives as "pdf.exe"
        assertEquals(SaveDocument("pdf.zip", ZIP), file(".pdf.exe", PDF, SniffedType.ZIP))
        assertEquals(SaveDocument("pdf.pdf", PDF), file("pdf", PDF, SniffedType.PDF))
    }

    @Test
    fun `should take the kind's word when stripping leaves no stem`() {
        // The sanitiser never passes such a name; the fallback is checked on the stem itself
        assertEquals("", SavedDocuments.stem(". .pdf"))
        assertEquals("report", SavedDocuments.stem("report.pdf.exe"))
        assertEquals("minutes.v2", SavedDocuments.stem("minutes.v2.pdf"))
    }

    // No filename

    @Test
    fun `should name an item without a filename by its kind, with the extension of what its bytes are`() {
        assertEquals(SaveDocument("photo.jpg", JPEG), unnamed(AttachmentKind.IMAGE, JPEG, SniffedType.JPEG))
        assertEquals(SaveDocument("photo.png", PNG), unnamed(AttachmentKind.IMAGE, PNG, SniffedType.PNG))
        assertEquals(SaveDocument("video.mp4", MP4), unnamed(AttachmentKind.VIDEO, MP4, SniffedType.MP4))
        // Nyx's own voice notes lead with an MP4 brand, which confirms the audio type they claim
        assertEquals(SaveDocument("voice-message.m4a", M4A), unnamed(AttachmentKind.VOICE, M4A, SniffedType.MP4))
        assertEquals(SaveDocument("voice-message.m4a", M4A), unnamed(AttachmentKind.VOICE, M4A, SniffedType.M4A))
        assertEquals(SaveDocument("file.bin", OCTET), unnamed(AttachmentKind.FILE, OCTET, SniffedType.UNKNOWN))
        assertEquals(SaveDocument("file.pdf", PDF), unnamed(AttachmentKind.FILE, PDF, SniffedType.PDF))
    }

    @Test
    fun `should name an unnamed item whose bytes are not its claim by what they are`() {
        assertEquals(SaveDocument("photo.png", PNG), unnamed(AttachmentKind.IMAGE, JPEG, SniffedType.PNG))
        assertEquals(SaveDocument("photo.bin", OCTET), unnamed(AttachmentKind.IMAGE, JPEG, SniffedType.HTML))
        assertEquals(SaveDocument("video.bin", OCTET), unnamed(AttachmentKind.VIDEO, MP4, SniffedType.QUICKTIME))
        assertEquals(SaveDocument("voice-message.zip", ZIP), unnamed(AttachmentKind.VOICE, M4A, SniffedType.ZIP))
    }

    @Test
    fun `should treat a blank filename as none`() {
        assertEquals(SaveDocument("file.pdf", PDF), SavedDocuments.of(PDF, SniffedType.PDF, "  ", "file"))
        assertEquals(SaveDocument("file.pdf", PDF), SavedDocuments.of(PDF, SniffedType.PDF, "", "file"))
    }

    // Limits

    @Test
    fun `should keep the suggested name within the sanitiser's limits`() {
        // Given - a name at the limit with no extension of its own
        val saved = file("a".repeat(FilenameSanitizer.MAX_CODE_POINTS), PPTX, SniffedType.PPTX)

        // Then - the stem gives way to the extension
        assertEquals("a".repeat(FilenameSanitizer.MAX_CODE_POINTS - ".pptx".length) + ".pptx", saved.fileName)
        assertEquals(saved.fileName, FilenameSanitizer.sanitize(saved.fileName))
    }

    @Test
    fun `should strip a borrowed extension the length limit's cut leaves at the end of the stem`() {
        // Given - names at the code point limit whose last part but one is a borrowed extension
        // and more, so stripping looks past it; the new extension then cuts it down to that one
        val exe = file("a".repeat(120) + ".exebc.x", PDF, SniffedType.ZIP)
        val pdf = file("a".repeat(120) + ".pdfbc.x", PDF, SniffedType.ZIP)

        // Then - the cut does not bring a double extension back
        assertEquals(SaveDocument("a".repeat(120) + ".zip", ZIP), exe)
        assertEquals(SaveDocument("a".repeat(120) + ".zip", ZIP), pdf)
        assertEquals(exe.fileName, FilenameSanitizer.sanitize(exe.fileName))
    }

    @Test
    fun `should strip a borrowed extension the byte limit's cut leaves at the end of the stem`() {
        // Given - 254 UTF-8 bytes in 89 code points, which the new extension takes over the byte limit
        val name = "漢".repeat(82) + ".exeé.x"
        assertEquals(name, FilenameSanitizer.sanitize(name))

        // When
        val saved = file(name, PDF, SniffedType.ZIP)

        // Then - the cut to `….exe` is stripped too
        assertEquals(SaveDocument("漢".repeat(82) + ".zip", ZIP), saved)
        assertEquals(saved.fileName, FilenameSanitizer.sanitize(saved.fileName))
    }

    @Test
    fun `should never suggest a reserved stem`() {
        assertEquals(SaveDocument("file.pdf", PDF), file("CON.pdf", PDF, SniffedType.PDF))
        assertEquals(SaveDocument("file.zip", ZIP), file("NUL.pdf.exe", PDF, SniffedType.ZIP))
    }

    @Test
    fun `should keep the name and the type out of its text`() {
        assertEquals("SaveDocument", file("secret plans.pdf", PDF, SniffedType.PDF).toString())
    }

    private fun file(name: String, claimedType: String, sniffed: SniffedType) = SavedDocuments.of(claimedType, sniffed, name, "file")

    private fun unnamed(kind: AttachmentKind, claimedType: String, sniffed: SniffedType) = SavedDocuments.of(claimedType, sniffed, null, WORDS.getValue(kind))

    private companion object {
        /** The words the callers pass, short ones here so a name shows which was taken. */
        val WORDS = mapOf(AttachmentKind.IMAGE to "photo", AttachmentKind.VIDEO to "video", AttachmentKind.VOICE to "voice-message", AttachmentKind.FILE to "file")

        const val PDF = "application/pdf"
        const val TEXT = "text/plain"
        const val ZIP = "application/zip"
        const val JPEG = "image/jpeg"
        const val PNG = "image/png"
        const val MP4 = "video/mp4"
        const val M4A = "audio/mp4"
        const val EPUB = "application/epub+zip"
        const val OCTET = "application/octet-stream"
        const val DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        const val PPTX = "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        const val ODS = "application/vnd.oasis.opendocument.spreadsheet"
    }
}
