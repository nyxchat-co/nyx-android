package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.unit.Dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.ui.chat.AttachmentAction
import com.nyx.nyxchat.ui.chat.AttachmentStatus
import com.nyx.nyxchat.ui.chat.AttachmentUi
import com.nyx.nyxchat.ui.theme.Dimensions
import kotlinx.coroutines.launch

/**
 * Where one cell of an album stands, for the tile that fills it.
 *
 * @property position the cell's place in the whole message, from 1, for its spoken label: it counts
 *   on across pages, so "Photo 6 of 9" is the sixth picture wherever it is.
 * @property total how many pictures and videos the message has.
 * @property onFailure a picture that did not decode (or decoded after all), reported so the grid can
 *   say it in its one line; the cell itself only has room for a badge.
 * @property label the cell's spoken label when its place in a whole is not the thing to say: a grid
 *   that pages a whole history knows no total. Null says "Photo 2 of 6" from [position] and [total].
 */
@Immutable
internal data class AlbumCell(
    val position: Int,
    val total: Int,
    val onFailure: (String, AttachmentStatus?) -> Unit,
    val label: String? = null,
)

/** How the cells of one album page sit in the bubble's width (`docs/protocols/attachments.md`, "On the device"). */
internal enum class AlbumLayout {
    /** One cell, the page's whole width. */
    SINGLE,

    /** Two cells side by side. */
    PAIR,

    /** One tall cell with two stacked beside it. */
    FEATURE,

    /** Two by two. */
    QUAD,
}

/** A page of an album holds at most this many cells, the 2 by 2 of [AlbumLayout.QUAD]. */
internal const val ALBUM_PAGE_SIZE = 4

internal fun albumLayout(count: Int): AlbumLayout = when {
    count <= 1 -> AlbumLayout.SINGLE
    count == 2 -> AlbumLayout.PAIR
    count == 3 -> AlbumLayout.FEATURE
    else -> AlbumLayout.QUAD
}

/** How many cells each page of an album of [count] items has: full pages, then what is left. */
internal fun albumPageSizes(count: Int): List<Int> = List(count) { it }.chunked(ALBUM_PAGE_SIZE).map { it.size }

/**
 * The pictures and videos of one message as pages of at most four cells, one page in the bubble at
 * a time and a swipe to the next (`docs/protocols/attachments.md`, "On the device"). A page is the width of a single
 * picture, its cells a [Dimensions.attachmentAlbumGap] apart and only its outer corners rounded.
 * Every page is the same square of [width], so the list does not jump between pages. With more than
 * one page, dots under the grid say which.
 *
 * @param edgeToEdge the pictures run to the bubble's edge: the grid is the whole bubble's width and
 *   the bubble cuts its corners.
 * @param meta the time line drawn in the bottom corner of the grid, over whichever page is showing.
 *
 * Each cell is the item's own tile, so thumbnails, progress, Download, Cancel and the export menu
 * behave as in a single-picture bubble. A cell has no line under it: a problem shows as a badge in
 * the cell, and the album says the first one once, underneath.
 *
 * The pager only scrolls sideways, so a vertical drag over it is the chat list's. A screen reader
 * focuses the dots, which read "Page 1 of 2" as a live region, so a page change is announced, and
 * offer "Next page" and "Previous page" as actions, since the cells of the other pages are not
 * on screen to be reached.
 */
@Composable
internal fun AlbumGrid(
    items: List<AttachmentUi>,
    onBubble: Color,
    onAction: (AttachmentUi, AttachmentAction) -> Unit,
    modifier: Modifier = Modifier,
    edgeToEdge: Boolean = false,
    meta: (@Composable BoxScope.() -> Unit)? = null,
) {
    val gap = Dimensions.attachmentAlbumGap
    val width = AttachmentBubbleDefaults.mediaWidth(edgeToEdge)
    val pages = remember(items) { items.chunked(ALBUM_PAGE_SIZE) }
    // Every page is a square of the album's width, so a last page of one is that picture's own
    // bubble and the album is the size of any other picture. A bubble narrower than the width
    // (a small screen, a split window) narrows the page and keeps it square.
    val failures = remember { mutableStateMapOf<String, AttachmentStatus>() }
    val cellFailure = remember(failures) {
        { id: String, status: AttachmentStatus? ->
            if (status == null) {
                failures.remove(id)
            } else {
                failures[id] = status
            }
            Unit
        }
    }
    val pageCount by rememberUpdatedState(pages.size)
    val pagerState = rememberPagerState { pageCount }
    val scope = rememberCoroutineScope()

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing),
    ) {
        Box(Modifier.widthIn(max = width).aspectRatio(1f)) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                pageSpacing = Dimensions.messageRowSpacing,
                key = { page -> pages[page].first().id },
            ) { page ->
                val cells = pages[page]
                Box(Modifier.fillMaxSize()) {
                    // The bubble cuts an edge-to-edge grid; a padded one is rounded here
                    Box(
                        Modifier
                            .fillMaxSize()
                            .then(if (edgeToEdge) Modifier else Modifier.clip(AttachmentBubbleDefaults.tileShape)),
                    ) {
                        AlbumPage(
                            cells = cells,
                            firstPosition = page * ALBUM_PAGE_SIZE + 1,
                            total = items.size,
                            gap = gap,
                            onBubble = onBubble,
                            onAction = onAction,
                            onFailure = cellFailure,
                        )
                    }
                }
            }
            meta?.invoke(this)
        }

        if (pages.size > 1) {
            PageDots(
                pagerState = pagerState,
                width = width,
                onBubble = onBubble,
                onPage = { page -> scope.launch { pagerState.animateScrollToPage(page) } },
            )
        }

        // One line for the whole album: what cannot come right first, then an organisation's
        // verdict, then where a pending item stands
        val shown = items.firstNotNullOfOrNull { item -> (failures[item.id] ?: item.status?.takeIf { it.isTerminal })?.let { it to item } }
            ?: items.firstNotNullOfOrNull { item -> item.status?.takeIf { it.isFailure }?.let { it to item } }
            ?: items.firstNotNullOfOrNull { item -> item.status?.let { it to item } }
        if (shown != null) {
            StatusLine(
                status = shown.first,
                kind = shown.second.claimedKind,
                onBubble = onBubble,
                modifier = if (edgeToEdge) Modifier.padding(Dimensions.messageBubblePadding) else Modifier,
            )
        }
    }
}

/** One page: [cells] in the layout their count gets, numbered on from [firstPosition]. */
@Composable
private fun AlbumPage(
    cells: List<AttachmentUi>,
    firstPosition: Int,
    total: Int,
    gap: Dp,
    onBubble: Color,
    onAction: (AttachmentUi, AttachmentAction) -> Unit,
    onFailure: (String, AttachmentStatus?) -> Unit,
) {
    @Composable
    fun Cell(index: Int, slot: Modifier) {
        val item = cells[index]
        key(item.id) {
            Box(slot) {
                val cell = AlbumCell(position = firstPosition + index, total = total, onFailure = onFailure)
                when (item.kind) {
                    AttachmentKind.VIDEO -> VideoTile(item, onBubble, onAction, cell)
                    else -> ImageTile(item, onBubble, onAction, cell)
                }
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(gap)) {
        when (albumLayout(cells.size)) {
            AlbumLayout.SINGLE -> Box(Modifier.fillMaxSize()) { Cell(0, Modifier.fillMaxSize()) }
            AlbumLayout.PAIR -> AlbumRow(Modifier.fillMaxSize(), gap) {
                Cell(0, cellInRow())
                Cell(1, cellInRow())
            }
            AlbumLayout.FEATURE -> AlbumRow(Modifier.fillMaxSize(), gap) {
                Cell(0, cellInRow())
                Column(cellInRow(), verticalArrangement = Arrangement.spacedBy(gap)) {
                    Cell(1, cellInColumn())
                    Cell(2, cellInColumn())
                }
            }
            AlbumLayout.QUAD -> {
                AlbumRow(Modifier.weight(1f).fillMaxWidth(), gap) {
                    Cell(0, cellInRow())
                    Cell(1, cellInRow())
                }
                AlbumRow(Modifier.weight(1f).fillMaxWidth(), gap) {
                    Cell(2, cellInRow())
                    Cell(3, cellInRow())
                }
            }
        }
    }
}

@Composable
private fun AlbumRow(modifier: Modifier, gap: Dp, content: @Composable RowScope.() -> Unit) {
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(gap), content = content)
}

/** A cell that takes its equal share of the row's width and all its height. */
private fun RowScope.cellInRow(): Modifier = Modifier
    .weight(1f)
    .fillMaxHeight()

/** A cell that takes its equal share of the column's height and all its width. */
private fun ColumnScope.cellInColumn(): Modifier = Modifier
    .weight(1f)
    .fillMaxWidth()

/**
 * The dots under an album of several pages: the current one solid, the rest dim. One focusable
 * node for a screen reader, "Page 1 of 3", announced when it changes, with the page actions.
 */
@Composable
private fun PageDots(pagerState: PagerState, width: Dp, onBubble: Color, onPage: (Int) -> Unit) {
    val count = pagerState.pageCount
    val current = pagerState.currentPage
    val description = stringResource(R.string.attachment_album_page, current + 1, count)
    val nextLabel = stringResource(R.string.attachment_album_page_next)
    val previousLabel = stringResource(R.string.attachment_album_page_previous)
    Row(
        modifier = Modifier
            .widthIn(max = width)
            .fillMaxWidth()
            .clearAndSetSemantics {
                contentDescription = description
                liveRegion = LiveRegionMode.Polite
                customActions = listOf(
                    CustomAccessibilityAction(nextLabel) {
                        if (current >= count - 1) return@CustomAccessibilityAction false
                        onPage(current + 1)
                        true
                    },
                    CustomAccessibilityAction(previousLabel) {
                        if (current <= 0) return@CustomAccessibilityAction false
                        onPage(current - 1)
                        true
                    },
                )
            },
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall, Alignment.CenterHorizontally),
    ) {
        repeat(count) { page ->
            Box(
                modifier = Modifier
                    .size(Dimensions.attachmentAlbumDotSize)
                    .background(
                        onBubble.copy(alpha = if (page == current) 1f else AttachmentBubbleDefaults.TRACK_ALPHA),
                        CircleShape,
                    ),
            )
        }
    }
}
