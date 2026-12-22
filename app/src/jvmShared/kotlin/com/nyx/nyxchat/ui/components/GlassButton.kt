package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked

@Composable
fun GlassButton(
    text: String,
    onClick: () -> Unit,
    size: ButtonSize,
    modifier: Modifier = Modifier,
    fillMaxWidth: Boolean = false,
    enabled: Boolean = true,
    icon: NyxGlyph? = NyxIcons.ArrowNarrowRight,
    // Overrides the size's icon, for the round new-conversation button whose glyph is larger
    iconSizeOverride: Dp? = null,
    isRound: Boolean = false,
    // Accessible label for icon-only buttons, where `text` is empty and the icon carries the
    // meaning. Buttons that show text are already announced by that text.
    contentDescription: String? = null,
    // Keeps the label on one line, shrinking it from the size's font down to its minimum, for a
    // button that shares a row or carries a long translated label
    fitOneLine: Boolean = false,
    // A long press, for a button with a second action behind it (the composer's Send: schedule).
    // Spoken by screen readers as `onLongClickLabel`; both are ignored while the button is disabled.
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    // Announced with the label when the button is one of a set of choices
    isSelected: Boolean? = null,
    // A destructive confirm keeps its colour inside the ring: the pill and its label take these
    pillColor: Color = NyxTheme.colors.content,
    pillContentColor: Color = NyxTheme.colors.onContent,
) {
    val glassShape = if (isRound) CircleShape else RoundedCornerShape(50.dp)
    val pillShape = if (isRound) CircleShape else RoundedCornerShape(48.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val contentPadding = if (isRound) PaddingValues() else PaddingValues(size.horizontalPadding, size.verticalPadding)
    val sizeModifier = if (isRound) Modifier.size(size.height) else Modifier.defaultMinSize(minHeight = size.height)
    val iconSize = iconSizeOverride ?: if (text.isEmpty()) Dimensions.iconSizeMedium else size.iconSize
    val labelSizing = if (fitOneLine) {
        TextAutoSize.StepBased(size.minTextSize, size.textStyle.fontSize, 0.5.sp)
    } else {
        null
    }

    // Hoisted so the `semantics { }` blocks below read a plain local. Inside one, the simple
    // name `contentDescription` still resolves to this parameter rather than to the receiver's
    // extension property, so assignments there must be qualified with `this.`.
    val accessibleLabel = contentDescription

    if (enabled) {
        // Enabled state - Glass container with 4dp padding
        Box(
            modifier = modifier.then(
                if (fillMaxWidth) Modifier.fillMaxWidth() else Modifier.wrapContentSize(),
            )
                .then(sizeModifier)
                .glassRing(glassShape)
                .padding(Dimensions.buttonRingInset),
            // A button given a size (a width, a weight) passes it on, so the white pill fills the
            // ring instead of hugging its label: the enabled button is then exactly as big as the
            // disabled one, which already filled its bounds, and nothing jumps when it switches.
            propagateMinConstraints = true,
        ) {
            // White button inside - clickable, no ripple
            Box(
                // No wrapContentSize here: it would shrink the pill back to its label inside the
                // size the ring passes down (see propagateMinConstraints above)
                modifier = Modifier
                    .then(if (fillMaxWidth) Modifier.fillMaxWidth() else Modifier)
                    .background(color = pillColor, shape = pillShape)
                    .combinedClickable(
                        interactionSource = interactionSource,
                        indication = null,
                        enabled = enabled,
                        role = Role.Button,
                        onLongClickLabel = onLongClickLabel,
                        onLongClick = onLongClick,
                        onClick = { if (enabled) onClick() },
                    )
                    .semantics {
                        accessibleLabel?.let { this.contentDescription = it }
                        isSelected?.let { this.selected = it }
                    }
                    .padding(contentPadding),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (text.isNotEmpty()) {
                        Text(
                            text = text,
                            style = size.textStyle.tracked(),
                            color = pillContentColor,
                            maxLines = if (fitOneLine) 1 else Int.MAX_VALUE,
                            overflow = if (fitOneLine) TextOverflow.Ellipsis else TextOverflow.Clip,
                            autoSize = labelSizing,
                        )
                        if (icon != null) {
                            Spacer(modifier = Modifier.width(Dimensions.buttonIconGap))
                        }
                    }
                    if (icon != null) {
                        NyxIcon(
                            glyph = icon,
                            contentDescription = null,
                            tint = pillContentColor,
                            modifier = Modifier.requiredSize(iconSize),
                        )
                    }
                }
            }
        }
    } else {
        // Disabled state
        Box(
            modifier = modifier
                .then(if (fillMaxWidth) Modifier.fillMaxWidth() else Modifier.wrapContentSize())
                .then(sizeModifier)
                .padding(Dimensions.buttonRingInset) // Match glass container outer padding
                // A disabled GlassButton was a bare Box: no role, no disabled flag, nothing for a
                // screen reader to land on, so the control silently disappeared while greyed out.
                // Inside the ring, so its bounds are the grey fill, like the pill of an enabled one.
                .semantics {
                    role = Role.Button
                    disabled()
                    accessibleLabel?.let { this.contentDescription = it }
                }
                .grayFill(glassShape, GrayTone.Muted)
                // A floating button lies over the content: a tap on the disabled one is not for what is under it
                .pointerInput(Unit) {}
                .padding(contentPadding),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (text.isNotEmpty()) {
                    Text(
                        text = text,
                        style = size.textStyle.tracked(),
                        color = NyxTheme.colors.content.copy(alpha = 0.25f),
                        maxLines = if (fitOneLine) 1 else Int.MAX_VALUE,
                        overflow = if (fitOneLine) TextOverflow.Ellipsis else TextOverflow.Clip,
                        autoSize = labelSizing,
                    )
                    if (icon != null) {
                        Spacer(modifier = Modifier.width(Dimensions.buttonIconGap))
                    }
                }
                if (icon != null) {
                    NyxIcon(
                        glyph = icon,
                        contentDescription = null,
                        tint = NyxTheme.colors.content.copy(alpha = 0.25f),
                        modifier = Modifier.requiredSize(iconSize),
                    )
                }
            }
        }
    }
}
