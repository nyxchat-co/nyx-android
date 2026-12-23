package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.isSpecified
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxColors

/**
 * Shapes and opacities that make up the chat bubble language.
 *
 * The alphas are opacities, never colors (the bubbles are drawn solid, those opacities composited over the chat background) — the hue always comes from
 * `MaterialTheme.colorScheme`, so bubbles follow the theme instead of pinning white. The values
 * match [com.nyx.nyxchat.ui.settings.components.SettingsDefaults] so a bubble reads as the same
 * glass the rest of the app is made of.
 */
object MessageItemDefaults {

    /**
     * Our own bubble. The end side is the sender's side: its top corner tightens when the bubble
     * continues a run from above, its bottom corner when a message of the run follows.
     */
    fun ownBubbleShape(joinsPrevious: Boolean, joinsNext: Boolean): Shape = RoundedCornerShape(
        topStart = Dimensions.cornerRadiusXLarge,
        topEnd = if (joinsPrevious) Dimensions.cornerRadiusSmall else Dimensions.cornerRadiusXLarge,
        bottomStart = Dimensions.cornerRadiusXLarge,
        bottomEnd = if (joinsNext) Dimensions.cornerRadiusSmall else Dimensions.cornerRadiusXLarge,
    )

    /** Someone else's bubble, mirrored: the start side is the sender's side. */
    fun otherBubbleShape(joinsPrevious: Boolean, joinsNext: Boolean): Shape = RoundedCornerShape(
        topStart = if (joinsPrevious) Dimensions.cornerRadiusSmall else Dimensions.cornerRadiusXLarge,
        topEnd = Dimensions.cornerRadiusXLarge,
        bottomStart = if (joinsNext) Dimensions.cornerRadiusSmall else Dimensions.cornerRadiusXLarge,
        bottomEnd = Dimensions.cornerRadiusXLarge,
    )

    /** Fill of another person's bubble — the app's standard glass surface. */
    const val OTHER_BUBBLE_ALPHA = 0.05f

    /** [OTHER_BUBBLE_ALPHA] of the content colour as the solid colour it looks like over the chat background. */
    fun otherBubbleFill(colors: NyxColors): Color = colors.solid(colors.content, OTHER_BUBBLE_ALPHA)

    /** Hairline border around another person's bubble. */
    const val OTHER_BUBBLE_BORDER_ALPHA = 0.15f

    /**
     * Fill of our own bubble while the message is still in flight or has failed. Dimming the
     * accent is what separates "on its way" from "delivered" at a glance, before the reader has
     * looked at the status glyph.
     */
    const val PENDING_BUBBLE_ALPHA = 0.55f

    /**
     * Message text on someone else's bubble, which sits on the background rather than on the
     * accent. Our own bubble draws its text at full `onPrimary`, so it has no alpha of its own.
     */
    const val BODY_ALPHA = 0.75f

    /**
     * [BODY_ALPHA] of [onBubble] as the opaque colour it looks like over [backdrop]. Text drawn
     * in it looks the same as dimmed text, but a colour emoji in it keeps its own colours: glyphs
     * are drawn with the text colour's alpha, so a translucent colour would dim them too.
     * Without a [backdrop] (our own bubbles, the composer bars) the colour stays translucent.
     */
    fun dimmedText(onBubble: Color, backdrop: Color = Color.Unspecified): Color {
        val dimmed = onBubble.copy(alpha = BODY_ALPHA)
        return if (backdrop.isSpecified) dimmed.compositeOver(backdrop) else dimmed
    }

    /**
     * Timestamp and status glyph. READ is the one status drawn at full strength instead, so it is
     * distinguishable from DELIVERED without relying on color.
     */
    const val META_ALPHA = 0.5f
}
