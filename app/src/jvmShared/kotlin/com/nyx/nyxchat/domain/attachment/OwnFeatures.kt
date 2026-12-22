package com.nyx.nyxchat.domain.attachment

import com.nyx.nyxchat.domain.attachment.model.AttachmentKind

/** What this build takes as a receiver of attachments (`docs/protocols/attachments.md`). */
object OwnFeatures {

    /**
     * The kinds this build takes as a receiver: a received item of any other kind is
     * stored as `REFUSED`. Every kind is downloaded, verified and shown, so every kind is listed.
     */
    val RECEIVE: Set<AttachmentKind> = AttachmentKind.entries.toSet()
}
