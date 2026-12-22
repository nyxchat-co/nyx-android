package com.nyx.nyxchat.ui.chat.components

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.ExportWarning

/**
 * The string resources of the confirmation an "Open with" or a "Share" asks for first
 * (`docs/protocols/attachments.md`, "On the device"), in the order they are shown: none for
 * [ExportWarning.NONE], the other-app line for a file, and the office line after it for an OOXML or
 * ODF document.
 */
fun exportConfirmationLines(warning: ExportWarning): List<Int> = when (warning) {
    ExportWarning.NONE -> emptyList()
    ExportWarning.OTHER_APP -> listOf(R.string.attachment_export_warning_other_app)
    ExportWarning.OFFICE_DOCUMENT -> listOf(R.string.attachment_export_warning_other_app, R.string.attachment_export_warning_office)
}
