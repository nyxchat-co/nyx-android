package com.nyx.nyxchat.data.attachments.export

import com.nyx.nyxchat.R
import com.nyx.nyxchat.data.attachments.crypto.FilenameSanitizer
import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.data.attachments.crypto.SniffedType
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.SaveDocument
import java.util.Locale

/**
 * The document "Save to device" creates (`docs/protocols/attachments.md`, "Descriptor: `navia-media/1.0/attachment`"), named
 * and typed by what the item's bytes are, as the gateway names a download. Pure: it reads
 * nothing.
 *
 * - **The type** is the claimed one when the bytes confirm it ([MediaSniffer.matchesClaim]), so a
 *   voice note whose MP4 brand confirms `audio/mp4` stays `m4a` and an OOXML package confirms the
 *   document type it claims, and the sniffed one otherwise. A type on the gateway's list
 *   ([EXTENSIONS]) gives the extension and is the type the document is created as. Any other is
 *   saved as `.bin`, of type `application/octet-stream`: HTML, SVG, XML, apps and Java archives,
 *   whose extension would hand the bytes to a browser or an installer; GIF, WebP, HEIF, AVIF and
 *   QuickTime, which no Nyx sender makes and which file managers and the media scanner decode for
 *   a preview unasked; an OOXML package whose head shows no part folder; and unknown bytes.
 * - **The stem** is the sanitised name without its extension and without every extension of a
 *   known type before it ([BORROWED_EXTENSIONS]), so `invoice.pdf` holding HTML lands as
 *   `invoice.bin` and `report.pdf.exe` holding a ZIP as `report.zip`. An extension is the part
 *   after the name's last dot when it is 1 to 16 ASCII letters and digits, a letter among them; a
 *   dot inside a name otherwise stays (`minutes.v2.pdf`, `Meeting 10.30`). The part before the
 *   first dot always stays, as the gateway keeps it. An item without a name takes its kind's word
 *   in the app's language ([wordOf], `Nyx photo`), as a shared copy of it does, and so does a name
 *   stripping would leave empty, which a sanitised name never is.
 * - **A name that already says its type** stays as sent: one whose only extension, in any case, is
 *   the type's own (`REPORT.PDF` and `photo.jpeg` holding what they say).
 *
 * The result is sanitised again, so a stem that gains an extension stays within the attachments protocol's limits.
 * That cut keeps the extension and shortens the stem, which can then end on a borrowed extension
 * that was followed by more before (`….exebc.x` cut to `….exe`), so the stem is stripped of those
 * once more after it. Stripping only shortens the name, so it stays within the limits.
 * Whistle threads offer no save; their `document.<ext>` names are [com.nyx.nyxchat.data.attachments.GenericFilenames].
 */
object SavedDocuments {

    /** The extension of a type off the gateway's list. */
    const val UNKNOWN_EXTENSION = "bin"

    /** The type a `.bin` document is created as. */
    const val UNKNOWN_MEDIA_TYPE = "application/octet-stream"

    /** The gateway's list (`SniffedType::extension` there): the types a save keeps, by their extension. */
    private val EXTENSIONS: Map<SniffedType, String> = mapOf(
        SniffedType.JPEG to "jpg",
        SniffedType.PNG to "png",
        SniffedType.MP4 to "mp4",
        SniffedType.M4A to "m4a",
        SniffedType.PDF to "pdf",
        SniffedType.ZIP to "zip",
        SniffedType.DOCX to "docx",
        SniffedType.XLSX to "xlsx",
        SniffedType.PPTX to "pptx",
        SniffedType.ODT to "odt",
        SniffedType.ODS to "ods",
        SniffedType.ODP to "odp",
        SniffedType.ODG to "odg",
        SniffedType.EPUB to "epub",
        SniffedType.TEXT to "txt",
    )

    /** The other spellings of a list type's extension that a name keeps as sent. */
    private val OTHER_SPELLINGS: Map<String, Set<String>> = mapOf("jpg" to setOf("jpeg"))

    /**
     * The extensions a name can borrow to look like another type: every one a file may not end in
     * to go to another app ([ExportPolicy.FORBIDDEN_EXTENSIONS]), documents, pictures, sound and
     * video, archives and disk images, and the programs and scripts of desktop systems. Each is
     * stripped wherever it ends the stem, so `report.pdf.exe` and `report.exe.pdf` lose both. Words
     * that are often part of a name, as `com` in `www.example.com.pdf`, are left off.
     */
    private val BORROWED_EXTENSIONS: Set<String> = ExportPolicy.FORBIDDEN_EXTENSIONS + setOf(
        UNKNOWN_EXTENSION,
        // Documents
        "pdf", "txt", "rtf", "csv", "tsv", "json", "doc", "docx", "docm", "dot", "dotx", "dotm",
        "xls", "xlsx", "xlsm", "xlsb", "xlt", "xltx", "xltm", "ppt", "pptx", "pptm", "pps", "ppsx",
        "ppsm", "pot", "potx", "potm", "odt", "ods", "odp", "odg", "odf", "ott", "ots", "otp", "xps",
        // Pictures, sound and video
        "jpg", "jpeg", "jpe", "jfif", "png", "gif", "webp", "heic", "heif", "avif", "bmp", "tif",
        "tiff", "ico", "psd", "mp3", "mp4", "m4a", "m4b", "m4v", "mov", "avi", "mkv", "webm", "wav",
        "ogg", "oga", "ogv", "opus", "flac", "aac", "amr", "3gp", "wma", "wmv", "mpg", "mpeg",
        // Archives and disk images
        "iso", "dmg", "vhd", "vhdx",
        // Programs and scripts
        "exe", "msi", "msix", "appx", "dll", "bat", "cmd", "scr", "pif", "cpl", "hta", "lnk", "reg",
        "vbs", "vbe", "jse", "wsf", "wsh", "ps1", "psm1", "sh", "deb", "rpm",
    )

    /** The string an item without a file name is named by, shared or saved: the kind's word, "Nyx photo" in English. */
    fun wordOf(kind: AttachmentKind): Int = when (kind) {
        AttachmentKind.IMAGE -> R.string.attachment_share_name_photo
        AttachmentKind.VIDEO -> R.string.attachment_share_name_video
        AttachmentKind.VOICE -> R.string.attachment_share_name_voice
        AttachmentKind.FILE -> R.string.attachment_share_name_file
    }

    /**
     * The document a save of an item claimed as [claimedType], whose bytes sniffed as [sniffedType]
     * and which is named [filename] (null or blank for none), creates. [kindWord] is the text of
     * [wordOf] its kind, which names it when its own name cannot.
     */
    fun of(claimedType: String, sniffedType: SniffedType, filename: String?, kindWord: String): SaveDocument {
        val type = typeOf(claimedType, sniffedType)
        val extension = EXTENSIONS[type]
        val mediaType = if (extension == null) UNKNOWN_MEDIA_TYPE else type.mediaType
        val savedExtension = extension ?: UNKNOWN_EXTENSION

        val name = filename?.takeIf { it.isNotBlank() }?.let(FilenameSanitizer::sanitize)
        if (name != null && saysType(name, savedExtension)) return SaveDocument(name, mediaType)
        val stem = name?.let(::stem)?.takeIf { it.isNotEmpty() } ?: kindWord
        // The sanitiser keeps the extension and cuts the stem, and the cut can end it on a
        // borrowed extension stripping had looked past (`….exebc` cut to `….exe`): strip again.
        val cut = FilenameSanitizer.sanitize("$stem.$savedExtension").substringBeforeLast('.')
        val kept = withoutBorrowedExtensions(cut).ifEmpty { kindWord }
        return SaveDocument("$kept.$savedExtension", mediaType)
    }

    /**
     * [name] without its extension and without every borrowed extension that then ends it, with
     * the whitespace and dots before each trimmed. Empty when nothing is left.
     */
    internal fun stem(name: String): String = withoutBorrowedExtensions(withoutLastExtension(name, ::isExtension))

    /** [name] without every borrowed extension that ends it, with the whitespace and dots before each trimmed. */
    private fun withoutBorrowedExtensions(name: String): String {
        var stem = name
        while (true) {
            val shorter = withoutLastExtension(stem) { it.lowercase(Locale.ROOT) in BORROWED_EXTENSIONS }
            if (shorter == stem) return stem
            stem = shorter
        }
    }

    /** The claimed type when the bytes confirm it and it is one the sniffer names, the sniffed type otherwise. */
    private fun typeOf(claimedType: String, sniffedType: SniffedType): SniffedType {
        if (!MediaSniffer.matchesClaim(claimedType, sniffedType)) return sniffedType
        return SniffedType.entries.firstOrNull { it.mediaType == claimedType } ?: sniffedType
    }

    /** Whether [name]'s one extension, in any case, is [extension] or another spelling of it. */
    private fun saysType(name: String, extension: String): Boolean {
        val withoutOwn = withoutLastExtension(name, ::isExtension)
        if (withoutOwn == name || stem(name) != withoutOwn) return false
        val own = name.substringAfterLast('.').lowercase(Locale.ROOT)
        return own == extension || own in OTHER_SPELLINGS[extension].orEmpty()
    }

    /** [name] cut before its last dot, and trimmed of the whitespace and dots there, when what follows that dot [strips]. */
    private fun withoutLastExtension(name: String, strips: (String) -> Boolean): String {
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || !strips(name.substring(dot + 1))) return name
        return name.substring(0, dot).trimEnd { it == '.' || it.isWhitespace() }
    }

    /** 1 to 16 ASCII letters and digits, a letter among them. */
    private fun isExtension(text: String): Boolean = text.length in 1..FilenameSanitizer.MAX_KEPT_EXTENSION &&
        text.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' } &&
        text.any { it in 'a'..'z' || it in 'A'..'Z' }
}
