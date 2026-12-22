package com.nyx.nyxchat.data.attachments

import com.nyx.nyxchat.data.attachments.crypto.SniffedType

/**
 * The name a whistle descriptor gives a file in place of the one the source picked
 * (`docs/protocols/attachments.md`, "Descriptor: `navia-media/1.0/attachment`"): `document.<ext>`, the extension from the type the file's bytes
 * sniffed as, or from the type it claims when the bytes said nothing, and `bin` for a type with no
 * extension here. Images and voice notes carry no `filename` member at all, which the attachments protocol allows: it
 * is optional, and meaningful for a file only.
 */
object GenericFilenames {

    /** The stem every generic file name has. */
    const val DOCUMENT_STEM = "document"

    /** The extension of a type this table does not know. */
    const val UNKNOWN_EXTENSION = "bin"

    /** `document.<ext>` for a file whose bytes sniffed as [sniffedType] and which claims [claimedType]. */
    fun document(sniffedType: String?, claimedType: String): String {
        val type = sniffedType?.takeIf { it != SniffedType.UNKNOWN.mediaType } ?: claimedType
        return "$DOCUMENT_STEM.${EXTENSIONS[type] ?: UNKNOWN_EXTENSION}"
    }

    private val EXTENSIONS: Map<String, String> = mapOf(
        SniffedType.JPEG.mediaType to "jpg",
        SniffedType.PNG.mediaType to "png",
        SniffedType.GIF.mediaType to "gif",
        SniffedType.WEBP.mediaType to "webp",
        SniffedType.HEIF.mediaType to "heic",
        SniffedType.AVIF.mediaType to "avif",
        SniffedType.MP4.mediaType to "mp4",
        SniffedType.M4A.mediaType to "m4a",
        SniffedType.QUICKTIME.mediaType to "mov",
        SniffedType.PDF.mediaType to "pdf",
        SniffedType.ZIP.mediaType to "zip",
        SniffedType.DOCX.mediaType to "docx",
        SniffedType.XLSX.mediaType to "xlsx",
        SniffedType.PPTX.mediaType to "pptx",
        SniffedType.ODT.mediaType to "odt",
        SniffedType.ODS.mediaType to "ods",
        SniffedType.ODP.mediaType to "odp",
        SniffedType.ODG.mediaType to "odg",
        SniffedType.EPUB.mediaType to "epub",
        SniffedType.APK.mediaType to "apk",
        SniffedType.JAR.mediaType to "jar",
        SniffedType.HTML.mediaType to "html",
        SniffedType.SVG.mediaType to "svg",
        SniffedType.XML.mediaType to "xml",
        SniffedType.TEXT.mediaType to "txt",
        "application/msword" to "doc",
        "application/vnd.ms-excel" to "xls",
        "application/vnd.ms-powerpoint" to "ppt",
        "application/rtf" to "rtf",
        "text/csv" to "csv",
        "audio/mpeg" to "mp3",
    )
}
