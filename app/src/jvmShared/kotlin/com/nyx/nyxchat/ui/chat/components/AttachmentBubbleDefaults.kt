package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import com.nyx.nyxchat.ui.theme.Dimensions

/**
 * Shapes and opacities of the attachment tiles inside a message bubble (`docs/protocols/attachments.md`, "On the device").
 *
 * As in [MessageItemDefaults], these are opacities and never colors: the hue is the bubble's own
 * content color, so a tile on the accent bubble and one on the glass bubble read as the same
 * language. The surface alphas repeat the glass values the rest of the app is made of.
 */
object AttachmentBubbleDefaults {

    /** A picture tile, a file card and the voice control are all cut to this corner. */
    val tileShape: Shape = RoundedCornerShape(Dimensions.attachmentTileCornerRadius)

    /** The width of a picture tile, and of an album: the bubble's content width. */
    val tileWidth: Dp = Dimensions.messageBubbleMaxWidth - Dimensions.messageBubblePadding * 2

    /**
     * The widest a picture or an album grows: the whole bubble when it has no padding
     * ([edgeToEdge]), the bubble's content width otherwise.
     */
    fun mediaWidth(edgeToEdge: Boolean): Dp = if (edgeToEdge) Dimensions.messageBubbleMaxWidth else tileWidth

    /** The shape a tile falls back to when the descriptor gives no usable size: a landscape photo. */
    const val DEFAULT_ASPECT_RATIO = 4f / 3f

    /**
     * The one shape of an organisation's image in a whistle thread (`docs/protocols/attachments.md`): every
     * such tile has it, whatever the image's own size, so the tile gives away nothing the image's
     * dimensions would.
     */
    const val ORGANISATION_IMAGE_ASPECT_RATIO = DEFAULT_ASPECT_RATIO

    /** Fill under a picture before anything is decoded, and of a file card's icon tile. */
    const val PLACEHOLDER_ALPHA = 0.12f

    /** Wash over a picture while a control or a line sits on it, so the glyph reads over any photo. */
    const val SCRIM_ALPHA = 0.45f

    /**
     * Scrim under the time line on a picture: black at this opacity, so white text over even a
     * pure white photo composites to 5.7:1, past the 4.5:1 small text needs. A fixed colour, never
     * the theme's, since the photo is lit whatever the theme is.
     */
    const val META_SCRIM_ALPHA = 0.6f

    /** Fill of the round control in the middle of a tile (play, download) and of the voice play button. */
    const val CONTROL_ALPHA = 0.2f

    /** Hairline around the voice control and the file card. */
    const val BORDER_ALPHA = 0.15f

    /** Track of the voice progress bar and of the transfer ring, under the moving part. */
    const val TRACK_ALPHA = 0.25f

    /** Secondary line on a card: size, type, time. */
    const val META_ALPHA = MessageItemDefaults.META_ALPHA

    /** A picture that could not be decoded is dimmed under its glyph. */
    const val FAILED_PICTURE_ALPHA = 0.3f
}
