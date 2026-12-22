package com.nyx.nyxchat.ui.chat

import androidx.compose.runtime.Immutable
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.WhistleAttachmentWarning

/**
 * One warning Send waits on in a whistle thread (`docs/protocols/attachments.md`), as its modal draws it: the
 * photo warning, with Cancel and Continue, or a document's sheet, with its "Keep the original name"
 * choice, Cancel and Send. A voice note's warning is not one of these: it stays on the held note's
 * chip, so it is in view before the note is sent.
 *
 * @property warning which warning the modal shows
 * @property sourceUri the document a [WhistleAttachmentWarning.DOCUMENT] sheet is for; null for the
 *   photo warning
 * @property displayName the provider's name of that document, which the sheet names it by; null
 *   when the provider names nothing, and for the photo warning
 * @property keepOriginalName the sheet's choice, off until the user turns it on: off sends the
 *   document as `document.<ext>`, on under its picked name
 */
@Immutable
data class WhistleConfirmation(
    val warning: WhistleAttachmentWarning,
    val sourceUri: String? = null,
    val displayName: String? = null,
    val keepOriginalName: Boolean = false,
) {
    /** The URI and the name stay out, so a confirmation never leaks its document into a log. */
    override fun toString(): String = "WhistleConfirmation(warning=$warning, keepOriginalName=$keepOriginalName)"
}

/**
 * The warnings Send on [items] waits on in a whistle thread, in the order they are shown:
 * the photo warning first when the selection holds a photo and the source [hasSentImage] there not
 * yet ([WhistleAttachmentWarning.of]), then one sheet per document, in selection order. Empty when
 * nothing needs saying, and the items go at once.
 */
internal fun whistleConfirmationsFor(items: List<PendingAttachment>, hasSentImage: Boolean): List<WhistleConfirmation> = buildList {
    if (items.any { it.kind == AttachmentKind.IMAGE }) {
        WhistleAttachmentWarning.of(AttachmentKind.IMAGE, hasSentImage)?.let { add(WhistleConfirmation(it)) }
    }
    items.filter { it.kind == AttachmentKind.FILE }.forEach { document ->
        add(WhistleConfirmation(WhistleAttachmentWarning.DOCUMENT, sourceUri = document.sourceUri, displayName = document.displayName))
    }
}
