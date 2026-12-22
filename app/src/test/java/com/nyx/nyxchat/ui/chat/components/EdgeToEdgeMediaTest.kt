package com.nyx.nyxchat.ui.chat.components

import com.nyx.nyxchat.domain.model.ReplyKind
import com.nyx.nyxchat.ui.chat.LinkPreviewUi
import com.nyx.nyxchat.ui.chat.MediaSummary
import com.nyx.nyxchat.ui.chat.QuoteUi
import com.nyx.nyxchat.ui.chat.ViewOnceStage
import com.nyx.nyxchat.ui.chat.ViewOnceUi
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EdgeToEdgeMediaTest {

    private val one = MediaSummary(listOf(AttachmentAlbumUiTest.photo(1)))

    private fun edge(
        media: MediaSummary?,
        quote: QuoteUi? = null,
        viewOnce: ViewOnceUi? = null,
        preview: LinkPreviewUi? = null,
    ) = isEdgeToEdgeMedia(media, quote = quote, viewOnce = viewOnce, preview = preview)

    @Test
    fun `pictures and videos alone run to the edge`() {
        assertTrue(edge(MediaSummary(listOf(AttachmentAlbumUiTest.photo(1)))))
        assertTrue(edge(MediaSummary(listOf(AttachmentAlbumUiTest.photo(1), AttachmentAlbumUiTest.video("v", 2)))))
    }

    @Test
    fun `a file or a voice note in the message keeps the padding`() {
        assertFalse(edge(MediaSummary(listOf(AttachmentAlbumUiTest.photo(1), AttachmentAlbumUiTest.FILE))))
        assertFalse(edge(MediaSummary(listOf(AttachmentAlbumUiTest.FILE))))
    }

    @Test
    fun `a text and an empty summary keep the padding`() {
        assertFalse(edge(null))
        assertFalse(edge(MediaSummary(emptyList())))
    }

    @Test
    fun `a reply, a link preview and a view-once message keep the padding`() {
        val quote = QuoteUi(targetId = "m", senderId = "s", isOwn = false, kind = ReplyKind.TEXT, text = "hi", available = true)
        val preview = LinkPreviewUi(url = "https://example.org", title = "t", description = null, host = "example.org", hasThumb = false)

        assertTrue(edge(one))
        assertFalse(edge(one, quote = quote))
        assertFalse(edge(one, preview = preview))
        assertFalse(edge(one, viewOnce = ViewOnceUi(ViewOnceStage.SENT, null)))
    }
}
