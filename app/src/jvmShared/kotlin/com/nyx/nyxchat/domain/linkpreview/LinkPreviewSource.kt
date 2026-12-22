package com.nyx.nyxchat.domain.linkpreview

import com.nyx.nyxchat.domain.model.LinkPreview

/**
 * Where a link preview comes from: the sender's phone loading the linked page
 * (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"). Receivers never call it.
 */
interface LinkPreviewSource {
    /** The preview of the https page at [url], or null when there is none to make. Never throws for a page that fails. */
    suspend fun fetch(url: String): LinkPreview?
}
