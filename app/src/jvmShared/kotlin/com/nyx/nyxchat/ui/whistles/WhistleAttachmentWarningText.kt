package com.nyx.nyxchat.ui.whistles

import androidx.annotation.StringRes
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.WhistleAttachmentWarning

/** The string resource of each warning of the source app (`docs/protocols/attachments.md`). */
@StringRes
fun whistleAttachmentWarningText(warning: WhistleAttachmentWarning): Int = when (warning) {
    WhistleAttachmentWarning.PHOTO -> R.string.attachment_whistle_warning_photo
    WhistleAttachmentWarning.DOCUMENT -> R.string.attachment_whistle_warning_document
    WhistleAttachmentWarning.VOICE -> R.string.attachment_whistle_warning_voice
}
