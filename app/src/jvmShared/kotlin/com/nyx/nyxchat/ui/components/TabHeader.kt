package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.selectableGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import kotlin.math.roundToInt

private val LargeTitleSize = 36.sp
private val LargeTitleSpacing = (-1.8).sp
private val SmallTitleSize = 24.sp

/**
 * How far a tab header has gone from large, 0, to small, 1: the content's [scrolled] offset over the [difference]
 * between the header's two heights, both in pixels.
 */
internal fun tabHeaderCollapse(scrolled: Int, difference: Int): Float = if (difference <= 0) 0f else (scrolled.toFloat() / difference).coerceIn(0f, 1f)

/** The scrolled offset of a lazy list: known while its first row is the first visible one, past any header after that. */
internal fun LazyListState.offsetFromTop(): Int = if (firstVisibleItemIndex > 0) Int.MAX_VALUE else firstVisibleItemScrollOffset

/**
 * Keeps a list at its offset from the top, while [header] is not yet small, when a row arrives above the first one or
 * moves up. A list holds its first row in place by default, which would leave the new row off the screen and make the
 * header jump to small. Call it where the rows are read.
 */
internal fun LazyListState.stayAtTop(header: TabHeaderState) = Snapshot.withoutReadObservation {
    if (!isScrollInProgress && firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset <= header.difference) {
        requestScrollToItem(0, firstVisibleItemScrollOffset)
    }
}

/** A screen reader reads it before the list under it, which it lies over. */
private fun Modifier.readBeforeContent() = semantics {
    isTraversalGroup = true
    traversalIndex = -1f
}

/**
 * A screen reader does not go to rows wholly behind this. It counts as covering them for carrying a property that
 * matters to accessibility, and `selectableGroup` is one that adds no stop of its own.
 */
private fun Modifier.coversForScreenReader() = semantics { selectableGroup() }

/** What a [TabScaffold], its header and its content share. */
@Stable
internal class TabHeaderState(
    private val scrolled: State<() -> Int>,
    private val collapses: State<Boolean>,
) {
    /** The header lies over the content and shrinks. Else the content stands under it. */
    val overContent: Boolean get() = collapses.value

    /** How much of the top of the content the large header covers. */
    var inset by mutableStateOf(0.dp)

    /** The large height less the small one, in pixels. */
    var difference by mutableIntStateOf(0)

    val collapse: Float by derivedStateOf { if (overContent) tabHeaderCollapse(scrolled.value(), difference) else 0f }

    val collapsedPixels: Int get() = (collapse * difference).roundToInt()

    /** The padding that keeps the content clear of the large header, with [top] and [bottom] of the content's own. */
    fun contentPadding(top: Dp = 0.dp, bottom: Dp = 0.dp): PaddingValues = UnderTabHeader(this, top, bottom)
}

/** Read when the content is measured, so a change of the header's height recomposes nothing. */
private data class UnderTabHeader(val state: TabHeaderState, val top: Dp, val bottom: Dp) : PaddingValues {
    override fun calculateTopPadding(): Dp = state.inset + top

    override fun calculateBottomPadding(): Dp = bottom

    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp = 0.dp

    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp = 0.dp
}

/**
 * [scrolled] is the content's offset from its top in pixels. With [collapses] false, and on a computer, the header
 * stays large above the content.
 */
@Composable
internal fun rememberTabHeaderState(collapses: Boolean = true, scrolled: () -> Int): TabHeaderState {
    val offset = rememberUpdatedState(scrolled)
    val shrinks = rememberUpdatedState(collapses && TAB_HEADERS_COLLAPSE)
    return remember { TabHeaderState(offset, shrinks) }
}

/**
 * A tab: [content] fills it, and [header] lies over the top of it. The content keeps clear of the header with
 * [TabHeaderState.contentPadding], which does not change as it scrolls: the header never changes the size or the offset
 * of what is under it, so a list a little longer than the screen does not flip between the two sizes.
 */
@Composable
internal fun TabScaffold(
    state: TabHeaderState,
    header: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    // A group, so the header's place in the reading order counts inside the tab only
    Layout(
        contents = listOf(content, header),
        modifier = modifier.semantics { isTraversalGroup = true },
    ) { (contentMeasurables, headerMeasurables), constraints ->
        val headers = headerMeasurables.map { it.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)) }
        val headerHeight = headers.sumOf { it.height }
        // Before the content is measured, which reads it
        state.inset = if (state.overContent) headerHeight.toDp() else 0.dp
        val contentTop = if (state.overContent) 0 else headerHeight
        val body = Constraints.fixed(constraints.maxWidth, (constraints.maxHeight - contentTop).coerceAtLeast(0))
        val bodies = contentMeasurables.map { it.measure(body) }
        layout(constraints.maxWidth, constraints.maxHeight) {
            // The header first, which the Tab key follows, and drawn above the content
            var y = 0
            headers.forEach {
                it.place(0, y, zIndex = 1f)
                y += it.height
            }
            bodies.forEach { it.place(0, contentTop) }
        }
    }
}

/**
 * The header of a tab: the [title], large at the top of the content and small once the difference in height has been
 * scrolled, with [navigation] before it and [actions] after it, which keep their size. It always measures as tall as
 * the large header; what it draws and what takes touches is only as tall as it looks. [selection] takes the place of
 * the title and the buttons while rows are picked, at the same height, so no row moves under the finger. A bar taller
 * than that, as with very large text, keeps its own height.
 */
@Composable
internal fun TabHeader(
    title: String,
    state: TabHeaderState,
    navigation: @Composable () -> Unit = {},
    selection: (@Composable () -> Unit)? = null,
    actions: @Composable () -> Unit = {},
) {
    val background = NyxTheme.colors.background
    Layout(
        contents = listOf(
            // The header's own surface: what scrolled under it is neither seen, touched nor read
            { Box(Modifier.background(background).pointerInput(Unit) {}.coversForScreenReader()) },
            navigation,
            {
                Text(
                    text = title,
                    fontSize = LargeTitleSize,
                    color = NyxTheme.colors.content,
                    fontWeight = FontWeight.Normal,
                    letterSpacing = tracked(LargeTitleSpacing),
                    fontFamily = BricolageGrotesque,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.semantics { heading() },
                )
            },
            actions,
            selection ?: {},
        ),
        modifier = Modifier.fillMaxWidth().readBeforeContent(),
    ) { (surfaces, leading, titles, trailing, picked), constraints ->
        val width = constraints.maxWidth
        val loose = Constraints(maxWidth = width)
        val side = Dimensions.contentPaddingHorizontal.roundToPx()
        val leadingPlaced = leading.map { it.measure(loose) }
        val trailingPlaced = trailing.map { it.measure(loose) }
        val pickedPlaced = picked.map { it.measure(Constraints.fixedWidth(width)) }
        // Unbounded, so it stays on one line; a title too wide for its place is drawn smaller
        val name = titles.single().measure(Constraints())
        val leadingWidth = leadingPlaced.sumOf { it.width }
        val gap = if (leadingPlaced.isEmpty()) 0 else Dimensions.spacingSmall.roundToPx()
        val trailingWidth = trailingPlaced.sumOf { it.width }
        val room = (width - 2 * side - leadingWidth - gap - trailingWidth).coerceAtLeast(0)
        val fit = if (name.width > room) room.toFloat() / name.width else 1f
        val smallScale = minOf(SmallTitleSize.toPx() / LargeTitleSize.toPx(), fit)
        val buttons = maxOf(
            Dimensions.minTouchTarget.roundToPx(),
            leadingPlaced.maxOfOrNull { it.height } ?: 0,
            trailingPlaced.maxOfOrNull { it.height } ?: 0,
        )
        val large = 2 * Dimensions.tabHeaderVerticalPadding.roundToPx() + maxOf(buttons, (name.height * fit).roundToInt())
        val small = 2 * Dimensions.tabHeaderVerticalPaddingCompact.roundToPx() + maxOf(buttons, (name.height * smallScale).roundToInt())
        // The header never shrinks below a selection bar that is taller than the small title
        val barHeight = if (selection != null) pickedPlaced.maxOfOrNull { it.height } ?: 0 else 0
        state.difference = (large - maxOf(small, barHeight)).coerceAtLeast(0)
        val collapse = state.collapse
        val height = maxOf(large - state.collapsedPixels, barHeight)
        val surface = surfaces.single().measure(Constraints.fixed(width, height))

        layout(width, maxOf(large, barHeight)) {
            surface.place(0, 0)
            if (selection != null) {
                pickedPlaced.forEach { it.place(0, (height - it.height) / 2) }
                return@layout
            }
            var x = side
            leadingPlaced.forEach {
                it.placeRelative(x, (height - it.height) / 2)
                x += it.width
            }
            name.placeRelativeWithLayer(x + gap, (height - name.height) / 2) {
                val scale = lerp(fit, smallScale, collapse)
                scaleX = scale
                scaleY = scale
                // It shrinks towards the side it starts on
                transformOrigin = TransformOrigin(if (layoutDirection == LayoutDirection.Rtl) 1f else 0f, 0.5f)
            }
            var end = width - side - trailingWidth
            trailingPlaced.forEach {
                it.placeRelative(end, (height - it.height) / 2)
                end += it.width
            }
        }
    }
}

/** What stands under the title of a tab and moves up with it, on the screen's own background. */
@Composable
internal fun TabHeaderExtras(state: TabHeaderState, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .offset { IntOffset(0, -state.collapsedPixels) }
            .fillMaxWidth()
            .background(NyxTheme.colors.background)
            .pointerInput(Unit) {}
            .readBeforeContent()
            .coversForScreenReader(),
    ) {
        // Over a list, glass would frost the rows behind the header into sight
        GlassStill(active = state.overContent) { content() }
    }
}
