package com.nyx.nyxchat.ui.chat

import androidx.compose.runtime.Immutable
import com.nyx.nyxchat.domain.model.LinkPreview

/**
 * Where the preview of the first https link in the composer's draft stands. One state per URL: a
 * URL is fetched once per draft, and a miss is remembered too, so retyping the text around it
 * does not fetch it again.
 */
@Immutable
sealed interface LinkPreviewDraft {
    /** The link as typed, which is also what the sent message's `link_preview.url` says. */
    val url: String

    /** The page is being loaded; the composer shows the host with a progress mark. */
    data class Loading(override val url: String) : LinkPreviewDraft {
        // Fixed text only: the address is what this app keeps out of logs
        override fun toString(): String = "Loading"
    }

    /** The preview is built and shown above the field, with its X. It goes with the next send. */
    data class Ready(override val url: String, val preview: LinkPreview) : LinkPreviewDraft {
        override fun toString(): String = "Ready"
    }

    /** The user closed it with the X: no preview for this link in this draft. */
    data class Dismissed(override val url: String) : LinkPreviewDraft {
        override fun toString(): String = "Dismissed"
    }
}
