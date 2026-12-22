package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import com.nyx.nyxchat.ui.chat.MediaSummary
import com.nyx.nyxchat.ui.theme.Dimensions

/**
 * The size of a picture or video in a bubble: the whole of it, with no crop, inside [maxWidth] by
 * [maxHeight]. It takes the full width when its shape allows, and gets narrower, keeping its
 * ratio, when the height cap is reached first.
 *
 * @param aspectRatio width over height as [com.nyx.nyxchat.ui.chat.AttachmentUi.aspectRatio] holds
 *   it (the stored size, else the thumbnail's); a missing or unusable one falls back to
 *   [AttachmentBubbleDefaults.DEFAULT_ASPECT_RATIO].
 */
internal fun fitMediaSize(aspectRatio: Float?, maxWidth: Dp, maxHeight: Dp): DpSize {
    val ratio = aspectRatio?.takeIf { it.isFinite() && it > 0f } ?: AttachmentBubbleDefaults.DEFAULT_ASPECT_RATIO
    val heightAtFullWidth = maxWidth / ratio
    return if (heightAtFullWidth <= maxHeight) {
        DpSize(maxWidth, heightAtFullWidth)
    } else {
        DpSize(maxHeight * ratio, maxHeight)
    }
}

/**
 * How a picture is drawn into its frame: a lone photo or video is shown whole ([ContentScale.Fit]),
 * so a ratio the frame had to hold to a range, or one that was not known, letterboxes on the
 * placeholder fill instead of cutting the picture; a cell of an album fills its slot
 * ([ContentScale.Crop]).
 */
internal fun mediaContentScale(cell: Boolean): ContentScale = if (cell) ContentScale.Crop else ContentScale.Fit

/** The widest a text bubble grows in a row [rowWidth] wide: the row less the opposite gutter, capped for tablets and landscape. */
internal fun textBubbleMaxWidth(rowWidth: Dp): Dp = (rowWidth - Dimensions.bubbleOppositeGutter).coerceIn(0.dp, Dimensions.bubbleMaxWidthCap)

/**
 * The widest a text bubble grows in this list, worked out once from the list's width so that a row
 * the selection mode shifts sideways keeps the width of the rest. Unspecified outside a list, where
 * the bubble takes it from the row it stands in.
 */
internal val LocalTextBubbleMaxWidth = compositionLocalOf { Dp.Unspecified }

/** Limits a text bubble to [LocalTextBubbleMaxWidth], or to [textBubbleMaxWidth] of the width its row offers. */
@Composable
internal fun Modifier.textBubbleWidth(): Modifier {
    val listMax = LocalTextBubbleMaxWidth.current
    return if (listMax.isSpecified) {
        widthIn(max = listMax)
    } else {
        layout { measurable, constraints ->
            val max = textBubbleMaxWidth(constraints.maxWidth.toDp()).roundToPx()
            val placeable = measurable.measure(constraints.copy(maxWidth = minOf(constraints.maxWidth, max)))
            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        }
    }
}

/**
 * The widest an edge-to-edge bubble of [media] grows: the width of its one picture or video, so a
 * long caption wraps under it and leaves no bare strip of bubble beside it; the full bubble for an
 * album, which fills it.
 */
internal fun edgeBubbleMaxWidth(media: MediaSummary): Dp {
    val visual = media.items.filter { it.isVisual }
    val full = AttachmentBubbleDefaults.mediaWidth(edgeToEdge = true)
    val single = visual.singleOrNull() ?: return full
    return fitMediaSize(single.aspectRatio, full, Dimensions.attachmentMediaMaxHeight).width
}
