package com.nyx.nyxchat.ui.appearance

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.ui.NyxTestTags
import com.nyx.nyxchat.ui.components.GlassBackdrop
import com.nyx.nyxchat.ui.components.GlassScene
import com.nyx.nyxchat.ui.components.GlowCheckmark
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxColors
import com.nyx.nyxchat.ui.theme.NyxDarkColors
import com.nyx.nyxchat.ui.theme.NyxLightColors
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * The three choices of palette as large preview cards: a small chat drawn in the palette each
 * stands for, with the phone's own setting shown as the two halves side by side. One card is
 * selected, with a check as well as a border so the choice does not rest on colour alone; a card
 * is a radio button of one group, as a screen reader and a keyboard read it.
 *
 * @param low cards of a window, wide and low, for a page that a computer shows without scrolling
 */
@Composable
fun ThemeChoiceCards(
    selected: ThemeMode,
    onSelect: (ThemeMode) -> Unit,
    modifier: Modifier = Modifier,
    low: Boolean = false,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(if (low) LOW_CARD_GAP else Dimensions.spacingSmall),
    ) {
        (if (low) LOW_CARD_ORDER else ThemeMode.entries).forEach { mode ->
            ThemeChoiceCard(
                mode = mode,
                selected = mode == selected,
                onSelect = { onSelect(mode) },
                low = low,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun ThemeChoiceCard(
    mode: ThemeMode,
    selected: Boolean,
    onSelect: () -> Unit,
    low: Boolean,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(if (low) LOW_CARD_RADIUS else Dimensions.cornerRadiusXLarge)
    val colors = NyxTheme.colors
    Column(
        modifier = modifier
            .testTag(NyxTestTags.themeCard(mode))
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (low) Modifier.height(LOW_CARD_HEIGHT) else Modifier.aspectRatio(CARD_ASPECT_RATIO))
                .clip(shape)
                .border(
                    width = if (selected) Dimensions.borderWidthMedium else Dimensions.borderWidthThin,
                    color = if (selected) colors.content else colors.content.copy(alpha = UNSELECTED_BORDER_ALPHA),
                    shape = shape,
                ),
        ) {
            // The preview is what the check's glass frosts
            GlassScene {
                GlassBackdrop(Modifier.matchParentSize()) {
                    when (mode) {
                        ThemeMode.DARK -> ThemePreview(NyxDarkColors, low)
                        ThemeMode.LIGHT -> ThemePreview(NyxLightColors, low)
                        ThemeMode.SYSTEM -> SystemPreview(low)
                    }
                }
                if (selected) {
                    // The row's selected state says it; the mark is for the eye, the one every
                    // pick-one list shows
                    GlowCheckmark(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(Dimensions.spacingSmall),
                    )
                }
            }
        }
        Text(
            text = stringResource(mode.labelRes()),
            fontFamily = Inter,
            fontSize = if (low) LOW_LABEL_SIZE else LABEL_SIZE,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = colors.content,
            textAlign = TextAlign.Center,
        )
    }
}

/** The phone's own setting: the dark preview on the left half and the light one on the right. */
@Composable
private fun SystemPreview(low: Boolean) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val fullWidth = maxWidth
        ThemePreview(NyxDarkColors, low)
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(fullWidth / 2)
                .fillMaxHeight()
                .clipToBounds(),
        ) {
            ThemePreview(
                NyxLightColors,
                low,
                modifier = if (low) Modifier.wrapContentWidth(Alignment.End, unbounded = true).width(fullWidth) else Modifier.requiredWidth(fullWidth).align(Alignment.CenterEnd),
            )
        }
    }
}

/** A small chat in [colors]: a title, a received and a sent bubble, and the message field. */
@Composable
private fun ThemePreview(colors: NyxColors, low: Boolean, modifier: Modifier = Modifier) {
    val line = RoundedCornerShape(if (low) LOW_LINE_RADIUS else PREVIEW_LINE_RADIUS)
    val bubbleHeight = if (low) LOW_BUBBLE_HEIGHT else PREVIEW_BUBBLE_HEIGHT
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .padding(if (low) LOW_PREVIEW_PADDING else PREVIEW_PADDING),
        verticalArrangement = Arrangement.spacedBy(PREVIEW_GAP),
    ) {
        Box(
            Modifier
                .fillMaxWidth(PREVIEW_TITLE_WIDTH)
                .height(PREVIEW_TITLE_HEIGHT)
                .background(colors.content, line),
        )
        Box(
            Modifier
                .fillMaxWidth(PREVIEW_RECEIVED_WIDTH)
                .height(bubbleHeight)
                .background(colors.content.copy(alpha = PREVIEW_RECEIVED_ALPHA), line),
        )
        Box(
            Modifier
                .align(Alignment.End)
                .fillMaxWidth(PREVIEW_SENT_WIDTH)
                .height(bubbleHeight)
                .background(colors.accentBrush, line),
        )
        if (!low) {
            Box(
                Modifier
                    .fillMaxWidth(PREVIEW_RECEIVED_WIDTH)
                    .height(bubbleHeight)
                    .background(colors.content.copy(alpha = PREVIEW_RECEIVED_ALPHA), line),
            )
        }
        Spacer(Modifier.weight(1f))
        Box(
            Modifier
                .fillMaxWidth()
                .height(if (low) LOW_FIELD_HEIGHT else PREVIEW_FIELD_HEIGHT)
                .then(
                    if (low) {
                        Modifier.background(colors.content.copy(alpha = PREVIEW_RECEIVED_ALPHA), line)
                    } else {
                        Modifier.border(Dimensions.borderWidthThin, colors.content.copy(alpha = PREVIEW_FIELD_BORDER_ALPHA), line)
                    },
                ),
        )
    }
}

@StringRes
internal fun ThemeMode.labelRes(): Int = when (this) {
    ThemeMode.DARK -> R.string.appearance_theme_dark
    ThemeMode.LIGHT -> R.string.appearance_theme_light
    ThemeMode.SYSTEM -> R.string.appearance_theme_system
}

private const val CARD_ASPECT_RATIO = 0.62f
private const val UNSELECTED_BORDER_ALPHA = 0.25f
private const val PREVIEW_TITLE_WIDTH = 0.45f
private const val PREVIEW_RECEIVED_WIDTH = 0.7f
private const val PREVIEW_SENT_WIDTH = 0.6f
private const val PREVIEW_RECEIVED_ALPHA = 0.14f
private const val PREVIEW_FIELD_BORDER_ALPHA = 0.35f
private val PREVIEW_PADDING = Dimensions.spacingSmall
private val PREVIEW_GAP = Dimensions.spacingSmall
private val PREVIEW_LINE_RADIUS = Dimensions.cornerRadiusMedium
private val PREVIEW_TITLE_HEIGHT = Dimensions.spacingSmall
private val PREVIEW_BUBBLE_HEIGHT = Dimensions.spacingLarge
private val PREVIEW_FIELD_HEIGHT = Dimensions.spacingLarge
private val LABEL_SIZE = 14.sp
private val LOW_CARD_ORDER = listOf(ThemeMode.DARK, ThemeMode.LIGHT, ThemeMode.SYSTEM)
private val LOW_CARD_HEIGHT = 132.dp
private val LOW_CARD_RADIUS = 16.dp
private val LOW_CARD_GAP = 14.dp
private val LOW_PREVIEW_PADDING = 14.dp
private val LOW_BUBBLE_HEIGHT = 18.dp
private val LOW_FIELD_HEIGHT = 14.dp
private val LOW_LINE_RADIUS = 6.dp
private val LOW_LABEL_SIZE = 13.sp
