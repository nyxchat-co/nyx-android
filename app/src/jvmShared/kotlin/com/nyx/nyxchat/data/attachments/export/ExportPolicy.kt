package com.nyx.nyxchat.data.attachments.export

import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.data.attachments.crypto.SniffedType
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.ExportAction
import com.nyx.nyxchat.domain.attachment.model.ExportOptions
import com.nyx.nyxchat.domain.attachment.model.ExportWarning
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.ConversationType
import java.util.Locale

/**
 * What an item may do outside the app (`docs/protocols/attachments.md`, "On the device"), from its row and its sniffed bytes
 * alone. Pure: it reads nothing.
 *
 * | | Direct and group | Whistle |
 * |---|---|---|
 * | Save to device | every kind | no |
 * | Open with | video, and files on the open-with list | no |
 * | Share | images, video and voice notes, and files on the open-with list | no |
 *
 * - **Items that are here whole** ([EXPORTABLE_STATES]): a received object verified on this device
 *   (`AVAILABLE`), and an item this device sent from its encryption on (`ENCRYPTED`, `UPLOADING`,
 *   `UPLOADED`), whose file holds the whole object under its key, so a file we sent can be
 *   downloaded again like one we received. Nothing else is offered.
 * - **Never a view-once item**: whatever its state, kind or side, so it cannot be opened in
 *   another app, shared or saved, and nothing of it is decrypted for that.
 * - **The open-with list** is of claimed types: `application/pdf`, `text/plain`, and the OOXML and
 *   ODF document types. A file goes to another app only when its claimed type is on it, its
 *   sniffed type agrees with that claim ([MediaSniffer.matchesClaim]), and its name does not end
 *   in the extension of a type that never goes ([FORBIDDEN_EXTENSIONS]). The sniffer tells ZIP
 *   containers apart by entry names the sender chose, so the list of claimed types is what keeps
 *   apps, archives and markup away from other apps; the intent carries the claimed type, never the
 *   sniffed one. A save stays on the device and is named and typed by the bytes instead
 *   ([SavedDocuments]).
 * - **Never to another app**: APK, HTML, XHTML, SVG, XML, JavaScript, vCard, iCalendar and
 *   archives, by type and by name. None of their types is on the list.
 * - **Images, video and voice** go only as what they claim and their bytes fit
 *   ([MediaSniffer.fitsKind]): a JPEG or PNG, an MP4. One that does not fit shows as a file
 *  , and as a file of an image or video type it is not on the list: save only. A video
 *   that fits also opens in the device's default player ([ExportAction.OPEN_WITH]); a picture or a
 *   voice note is only shared, since the app shows and plays those itself.
 * - **The confirmation**: a file that may go to another app asks first ([ExportWarning.OTHER_APP]),
 *   and an OOXML or ODF document adds the office line ([ExportWarning.OFFICE_DOCUMENT]). Images,
 *   video and voice notes ask nothing: re-encoded or sniffed media cannot fetch anything, and
 *   what this device sent was prepared by it.
 */
object ExportPolicy {

    private const val PDF = "application/pdf"

    /** The states whose file holds the whole object: a received item once verified, and one we sent from its encryption on. */
    val EXPORTABLE_STATES = setOf(TransferState.AVAILABLE, TransferState.ENCRYPTED, TransferState.UPLOADING, TransferState.UPLOADED)
    private const val TEXT = "text/plain"

    /** The OOXML and ODF document types: the open-with list's documents, which add the office line. */
    private val OFFICE_DOCUMENT_TYPES = setOf(
        SniffedType.DOCX.mediaType,
        SniffedType.XLSX.mediaType,
        SniffedType.PPTX.mediaType,
        SniffedType.ODT.mediaType,
        SniffedType.ODS.mediaType,
        SniffedType.ODP.mediaType,
        SniffedType.ODG.mediaType,
    )

    /** The claimed types a file may be opened with in another app, and shared as. */
    private val OPEN_WITH_TYPES = setOf(PDF, TEXT) + OFFICE_DOCUMENT_TYPES

    /**
     * The extensions of what never goes to another app, matched against the last extension of the
     * item's name: Android apps and their bundles, Java archives and dex, HTML, XHTML, SVG, XML
     * and XSLT, JavaScript, vCard, iCalendar, and archives. A claim on the open-with list with a
     * name like `invoice.pdf.apk` is the sign of a file made to be two things at once. A save
     * strips each of them from the name it suggests ([SavedDocuments]).
     */
    internal val FORBIDDEN_EXTENSIONS = setOf(
        "apk", "apks", "apkm", "xapk", "aab", "dex", "jar",
        "html", "htm", "shtml", "xhtml", "xht", "mht", "mhtml", "svg", "svgz", "xml", "xsl", "xslt",
        "js", "mjs", "cjs", "vcf", "vcard", "ics", "ical", "ifb",
        "zip", "7z", "rar", "tar", "gz", "tgz", "bz2", "xz", "zst", "cab", "epub",
    )

    /**
     * What an item with these values offers.
     *
     * @param kind the item's kind
     * @param claimedType the media type its descriptor claims
     * @param sniffedType what its decrypted first bytes are, or null when they were not read
     * @param filename its sanitised name, files only
     * @param conversation the kind of conversation its message is in
     * @param state where it is in its pipeline
     * @param viewOnce whether its message is view once, which is offered nothing; no default, so
     *   a caller that forgets it does not compile
     */
    fun decide(
        kind: AttachmentKind,
        claimedType: String,
        sniffedType: SniffedType?,
        filename: String?,
        conversation: ConversationType,
        state: TransferState,
        viewOnce: Boolean,
    ): ExportOptions {
        if (viewOnce || conversation == ConversationType.WHISTLE || state !in EXPORTABLE_STATES) return ExportOptions.NONE

        val toOtherApps = sniffedType != null &&
            !hasForbiddenExtension(filename) &&
            when (kind) {
                AttachmentKind.IMAGE, AttachmentKind.VIDEO, AttachmentKind.VOICE -> MediaSniffer.fitsKind(kind, claimedType, sniffedType)
                AttachmentKind.FILE -> claimedType in OPEN_WITH_TYPES && MediaSniffer.matchesClaim(claimedType, sniffedType)
            }
        if (!toOtherApps) return ExportOptions(setOf(ExportAction.SAVE), ExportWarning.NONE)

        return when (kind) {
            AttachmentKind.IMAGE, AttachmentKind.VOICE -> ExportOptions(setOf(ExportAction.SAVE, ExportAction.SHARE), ExportWarning.NONE)
            AttachmentKind.VIDEO -> ExportOptions(setOf(ExportAction.SAVE, ExportAction.OPEN_WITH, ExportAction.SHARE), ExportWarning.NONE)
            AttachmentKind.FILE -> ExportOptions(
                setOf(ExportAction.SAVE, ExportAction.OPEN_WITH, ExportAction.SHARE),
                if (claimedType in OFFICE_DOCUMENT_TYPES) ExportWarning.OFFICE_DOCUMENT else ExportWarning.OTHER_APP,
            )
        }
    }

    /** Whether [claimedType] could go to another app at all, before any byte is read. */
    internal fun mayGoToOtherApps(kind: AttachmentKind, claimedType: String): Boolean = when (kind) {
        AttachmentKind.IMAGE, AttachmentKind.VIDEO, AttachmentKind.VOICE -> true
        AttachmentKind.FILE -> claimedType in OPEN_WITH_TYPES
    }

    private fun hasForbiddenExtension(filename: String?): Boolean {
        val dot = filename?.lastIndexOf('.') ?: return false
        if (dot < 0) return false
        return filename.substring(dot + 1).lowercase(Locale.ROOT) in FORBIDDEN_EXTENSIONS
    }
}
