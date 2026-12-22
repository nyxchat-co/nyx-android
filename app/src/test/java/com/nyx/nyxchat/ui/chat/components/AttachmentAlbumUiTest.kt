package com.nyx.nyxchat.ui.chat.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.chat.AttachmentAction
import com.nyx.nyxchat.ui.chat.AttachmentStatus
import com.nyx.nyxchat.ui.chat.AttachmentUi
import com.nyx.nyxchat.ui.chat.MediaSummary
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The album of a message with two or more pictures and videos (`docs/protocols/attachments.md`, "On the device"): the layout
 * each count gets, the "+N" cell, the cells' spoken labels, and the per-item controls that stay in
 * the cells.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class AttachmentAlbumUiTest {

    // Layout

    @Test
    fun `should split the items into pages of four, the last with what is left`() {
        assertEquals(listOf(1), albumPageSizes(1))
        assertEquals(listOf(4), albumPageSizes(4))
        assertEquals(listOf(4, 1), albumPageSizes(5))
        assertEquals(listOf(4, 2), albumPageSizes(6))
        assertEquals(listOf(4, 4, 1), albumPageSizes(9))
    }

    @Test
    fun `should give each page the layout of its count`() {
        assertEquals(AlbumLayout.SINGLE, albumLayout(1))
        assertEquals(AlbumLayout.PAIR, albumLayout(2))
        assertEquals(AlbumLayout.FEATURE, albumLayout(3))
        assertEquals(AlbumLayout.QUAD, albumLayout(4))
    }

    @Test
    fun `a single picture stays the plain tile, with no album label`() {
        ComposeSemanticsHost { Album(photos(1)) }.use { host ->
            assertTrue(host.nodes().none { it.hasDescription("Photo 1 of 1") })
            assertEquals(1, host.nodes().count { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Open photo" })
        }
    }

    @Test
    fun `two pictures sit side by side, equal`() {
        ComposeSemanticsHost { Album(photos(2)) }.use { host ->
            val first = host.cell("Photo 1 of 2")
            val second = host.cell("Photo 2 of 2")

            assertEquals(first.size, second.size)
            assertEquals(first.boundsInRoot.top, second.boundsInRoot.top, 0.5f)
            assertTrue(second.boundsInRoot.left > first.boundsInRoot.right - 0.5f)
        }
    }

    @Test
    fun `three pictures are one tall cell and two stacked beside it`() {
        ComposeSemanticsHost { Album(photos(3)) }.use { host ->
            val large = host.cell("Photo 1 of 3")
            val top = host.cell("Photo 2 of 3")
            val bottom = host.cell("Photo 3 of 3")

            assertEquals(top.size, bottom.size)
            assertEquals(large.size.height.toFloat(), top.size.height + bottom.size.height + gapPx(large, top, bottom), 1f)
            assertEquals(large.size.width, top.size.width)
            assertTrue(top.boundsInRoot.left >= large.boundsInRoot.right - 0.5f)
            assertTrue(bottom.boundsInRoot.top >= top.boundsInRoot.bottom - 0.5f)
        }
    }

    @Test
    fun `four pictures are two by two`() {
        ComposeSemanticsHost { Album(photos(4)) }.use { host ->
            val cells = (1..4).map { host.cell("Photo $it of 4") }

            assertEquals(1, cells.map { it.size }.distinct().size)
            assertEquals(cells[0].boundsInRoot.top, cells[1].boundsInRoot.top, 0.5f)
            assertEquals(cells[2].boundsInRoot.top, cells[3].boundsInRoot.top, 0.5f)
            assertTrue(cells[2].boundsInRoot.top > cells[0].boundsInRoot.bottom - 0.5f)
            assertFalse(host.nodes().any { it.hasDescription("Photo 5 of 4") })
        }
    }

    @Test
    fun `six pictures are a 2 by 2 and a page of two, numbered on across pages`() {
        ComposeSemanticsHost { Album(photos(6)) }.use { host ->
            (1..4).forEach { host.cell("Photo $it of 6") }
            assertTrue(host.nodes().none { it.hasDescription("Photo 5 of 6") })
            val pagerTop = host.cell("Photo 1 of 6").boundsInRoot.top
            val pagerBottom = host.dots().boundsInRoot.top

            host.nextPage()

            assertTrue(host.nodes().none { it.hasDescription("Photo 1 of 6") })
            val fifth = host.cell("Photo 5 of 6")
            val sixth = host.cell("Photo 6 of 6")
            assertEquals(fifth.size, sixth.size)
            assertEquals(fifth.boundsInRoot.top, sixth.boundsInRoot.top, 0.5f)
            assertEquals("the bubble does not change height with the page", pagerBottom, host.dots().boundsInRoot.top, 0.5f)
            assertEquals("the shorter page sits at the top", pagerTop, fifth.boundsInRoot.top, 0.5f)
        }
    }

    @Test
    fun `a last page of one is the full width and sits at the top of the same height`() {
        ComposeSemanticsHost { Album(photos(9)) }.use { host ->
            val first = host.cell("Photo 1 of 9")
            val pagerTop = first.boundsInRoot.top
            val pagerBottom = host.dots().boundsInRoot.top
            val fullWidth = first.size.width * 2
            host.nextPage()
            host.nextPage()

            val ninth = host.cell("Photo 9 of 9")
            assertTrue(ninth.size.width >= fullWidth)
            assertTrue(ninth.boundsInRoot.bottom < pagerBottom - 1)
            assertEquals(pagerTop, ninth.boundsInRoot.top, 0.5f)
            assertEquals(pagerBottom, host.dots().boundsInRoot.top, 0.5f)
        }
    }

    @Test
    fun `the indicator shows only with more than one page, and says which`() {
        ComposeSemanticsHost { Album(photos(4)) }.use { host ->
            assertTrue(host.nodes().none { node -> node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.startsWith("Page ") } == true })
        }
        ComposeSemanticsHost { Album(photos(5)) }.use { host ->
            host.nodeWithContentDescription("Page 1 of 2")
            host.nextPage()
            host.nodeWithContentDescription("Page 2 of 2")
        }
    }

    @Test
    fun `a screen reader can go to the next and the previous page`() {
        ComposeSemanticsHost { Album(photos(5)) }.use { host ->
            // The node a screen reader lands on: it reads the page, announces a change, and offers the moves
            val focusable = host.nodeWithContentDescription("Page 1 of 2")
            assertEquals(listOf("Next page", "Previous page"), focusable.config.getOrNull(SemanticsActions.CustomActions)?.map { it.label })
            assertEquals(LiveRegionMode.Polite, focusable.config.getOrNull(SemanticsProperties.LiveRegion))
        }
        ComposeSemanticsHost { Album(photos(4)) }.use { host ->
            assertTrue(host.nodes().none { it.config.getOrNull(SemanticsActions.CustomActions) != null })
        }
    }

    @Test
    fun `a cell on the second page opens the viewer on its own item`() {
        val taps = mutableListOf<Pair<String, AttachmentAction>>()
        ComposeSemanticsHost { Album(photos(6)) { item, action -> taps += item.id to action } }.use { host ->
            host.nextPage()
            host.click(host.cell("Photo 6 of 6"))

            assertEquals(listOf("photo-6" to AttachmentAction.OPEN), taps)
        }
    }

    // Behaviour of the cells

    @Test
    fun `a cell opens the viewer on its own item, and a video cell says it is a video`() {
        val taps = mutableListOf<Pair<String, AttachmentAction>>()
        val items = photos(3) + video("clip", number = 4)
        ComposeSemanticsHost { Album(items) { item, action -> taps += item.id to action } }.use { host ->
            host.click(host.cell("Photo 2 of 4"))
            host.click(host.cell("Video 4 of 4"))

            assertEquals(listOf("photo-2" to AttachmentAction.OPEN, "clip" to AttachmentAction.OPEN), taps)
        }
    }

    @Test
    fun `three photos and a file are one grid with the file card under it`() {
        val items = photos(3) + FILE
        ComposeSemanticsHost { Album(items) }.use { host ->
            val cells = (1..3).map { host.cell("Photo $it of 3") }
            val card = host.nodeWithText("report.pdf")

            assertTrue(card.boundsInRoot.top >= cells.maxOf { it.boundsInRoot.bottom } - 0.5f)
        }
    }

    @Test
    fun `a file ahead of the photos still sits below the grid`() {
        val items = listOf(FILE) + photos(2)
        ComposeSemanticsHost { Album(items) }.use { host ->
            val card = host.nodeWithText("report.pdf")

            assertTrue(card.boundsInRoot.top >= host.cell("Photo 2 of 2").boundsInRoot.bottom - 0.5f)
        }
    }

    @Test
    fun `a download in a cell keeps its ring with Cancel, naming the cell's own item`() {
        val taps = mutableListOf<Pair<String, AttachmentAction>>()
        val downloading = photo(2).copy(
            state = TransferState.DOWNLOADING,
            progress = 0.4f,
            actions = setOf(AttachmentAction.CANCEL_DOWNLOAD),
            status = AttachmentStatus.DOWNLOADING,
        )
        ComposeSemanticsHost { Album(listOf(photo(1), downloading, photo(3))) { item, action -> taps += item.id to action } }.use { host ->
            val cancel = host.nodes().single { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Cancel download" }
            assertTrue(cancel.size.width > 0)

            host.click(cancel)

            assertEquals(listOf("photo-2" to AttachmentAction.CANCEL_DOWNLOAD), taps)
        }
    }

    @Test
    fun `a remote cell offers Download and a long press exports a received one that is here`() {
        val taps = mutableListOf<Pair<String, AttachmentAction>>()
        val remote = photo(2).copy(state = TransferState.REMOTE, actions = setOf(AttachmentAction.DOWNLOAD))
        val items = listOf(photo(1), remote)
        ComposeSemanticsHost { Album(items) { item, action -> taps += item.id to action } }.use { host ->
            host.click(host.nodes().single { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Download" })
            host.longClick(host.cell("Photo 1 of 2"))

            assertEquals(listOf("photo-2" to AttachmentAction.DOWNLOAD, "photo-1" to AttachmentAction.EXPORT), taps)
        }
    }

    @Test
    fun `a damaged cell carries a badge and the album says it once under the grid`() {
        val corrupt = { number: Int -> photo(number).copy(status = AttachmentStatus.CORRUPT, actions = emptySet()) }
        ComposeSemanticsHost { Album(listOf(photo(1), corrupt(2), corrupt(3))) }.use { host ->
            assertEquals("a badge in each damaged cell", 2, host.nodes().count { it.hasDescription("Couldn't be opened (damaged)") })
            assertEquals("one line for the album", 1, host.nodes().count { it.hasText("Couldn't be opened (damaged)") })
        }
    }

    @Test
    fun `an organisation's verdict on a readable source photo is no badge, only the line`() {
        val refused = photo(2).copy(status = AttachmentStatus.NOT_ACCEPTED_BY_ORGANISATION)
        ComposeSemanticsHost { Album(listOf(photo(1), refused)) }.use { host ->
            assertTrue(host.nodes().none { it.hasDescription("The organisation doesn't accept this file") })
            assertEquals(1, host.nodes().count { it.hasText("The organisation doesn't accept this file") })
        }
    }

    @Test
    fun `an expired item is a badge, and its line outranks a download under way`() {
        val downloading = photo(1).copy(state = TransferState.DOWNLOADING, progress = 0.2f, actions = emptySet(), status = AttachmentStatus.DOWNLOADING)
        val expired = photo(2).copy(status = AttachmentStatus.EXPIRED, actions = emptySet())
        ComposeSemanticsHost { Album(listOf(downloading, expired)) }.use { host ->
            assertEquals(1, host.nodes().count { it.hasDescription("Expired") })
            assertTrue(host.nodes().any { it.hasText("Expired") })
            assertFalse(host.nodes().any { it.hasText("Downloading…") })
        }
    }

    private fun ComposeSemanticsHost.cell(description: String): SemanticsNode = nodeWithContentDescription(description)

    /** The dots: the one focusable node that carries the page actions. */
    private fun ComposeSemanticsHost.dots(): SemanticsNode = nodes().firstOrNull { it.config.getOrNull(SemanticsActions.CustomActions) != null }
        ?: error("no node with page actions")

    /** Goes to the next page the way a screen reader does, and runs the scroll's frames. */
    private fun ComposeSemanticsHost.nextPage() {
        val next = dots().config.getOrNull(SemanticsActions.CustomActions)!!.single { it.label == "Next page" }
        next.action()
        repeat(40) { settle() }
    }

    private fun SemanticsNode.hasText(text: String): Boolean = config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.any { it.text == text } == true

    private fun SemanticsNode.hasDescription(description: String): Boolean = config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription)?.any { it == description } == true

    /** The gap between stacked cells, from how far the large cell's height is from the sum of theirs. */
    private fun gapPx(large: SemanticsNode, top: SemanticsNode, bottom: SemanticsNode): Float = bottom.boundsInRoot.top - top.boundsInRoot.bottom

    @androidx.compose.runtime.Composable
    private fun Album(
        items: List<AttachmentUi>,
        onAction: (AttachmentUi, AttachmentAction) -> Unit = { _, _ -> },
    ) {
        MyApplicationTheme {
            AttachmentItems(media = MediaSummary(items), onBubble = Color.White, playback = null, onAction = onAction)
        }
    }

    private fun photos(count: Int): List<AttachmentUi> = (1..count).map { photo(it) }

    internal companion object {
        fun photo(number: Int) = FILE.copy(
            id = "photo-$number",
            kind = AttachmentKind.IMAGE,
            claimedKind = AttachmentKind.IMAGE,
            mediaType = "image/jpeg",
            sniffedType = "image/jpeg",
            shownMediaType = "image/jpeg",
            aspectRatio = 4f / 3f,
            name = null,
            actions = setOf(AttachmentAction.OPEN, AttachmentAction.EXPORT),
        )

        fun video(id: String, number: Int) = photo(number).copy(
            id = id,
            kind = AttachmentKind.VIDEO,
            claimedKind = AttachmentKind.VIDEO,
            mediaType = "video/mp4",
            sniffedType = "video/mp4",
            shownMediaType = "video/mp4",
            durationMs = 12_000,
            actions = setOf(AttachmentAction.OPEN),
        )

        val FILE = AttachmentUi(
            id = "file-1",
            messageId = "message-1",
            kind = AttachmentKind.FILE,
            claimedKind = AttachmentKind.FILE,
            mediaType = "application/pdf",
            sniffedType = "application/pdf",
            shownMediaType = "application/pdf",
            typeMismatch = false,
            aspectRatio = null,
            durationMs = null,
            size = 184_000,
            name = "report.pdf",
            waveform = null,
            state = TransferState.AVAILABLE,
            progress = null,
            isOwn = false,
            previewRef = null,
            contentRef = null,
            actions = setOf(AttachmentAction.EXPORT),
            status = null,
        )
    }
}
