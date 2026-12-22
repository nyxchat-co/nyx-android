package com.nyx.nyxchat.data.attachments.export

import android.net.Uri

/**
 * A copy [AttachmentExporter] wrote for another app: its [uri] from [ExportFileProvider], the
 * [claimedType] the intent carries, and the item's sanitised [displayName], for the UI only.
 */
class ExportedFile(
    val uri: Uri,
    val claimedType: String,
    val displayName: String,
) {
    /** The URI, the type and the name stay out, so a copy never leaks them into a log. */
    override fun toString(): String = "ExportedFile"
}
