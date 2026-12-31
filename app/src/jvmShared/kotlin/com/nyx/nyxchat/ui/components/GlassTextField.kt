package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme

/** The corner radius of every text input. */
val GlassFieldShape = RoundedCornerShape(12.dp)

/**
 * The one text field of the app, on the same glass as the composer: [label] is the hint shown while
 * the field is empty and its spoken name. [isError] turns the hairline red and [supportingText]
 * sits under the field in the error colour then, in the secondary colour otherwise. [leadingIcon]
 * makes a search field; [trailing] is for a control inside the field such as a clear button.
 * [modifier] sizes the whole field, [fieldModifier] reaches the text input itself (a test tag, a
 * focus requester), and [description] is the spoken name when the hint is not a good one.
 */
@Composable
fun GlassTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    fieldModifier: Modifier = Modifier,
    description: String = label,
    enabled: Boolean = true,
    isError: Boolean = false,
    supportingText: String? = null,
    leadingIcon: NyxGlyph? = null,
    trailing: (@Composable () -> Unit)? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
) {
    GlassFieldFrame(
        label = label,
        showsLabel = value.isEmpty(),
        modifier = modifier,
        isError = isError,
        supportingText = supportingText,
        leadingIcon = leadingIcon,
        trailing = trailing,
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = fieldModifier.fillMaxWidth().semantics { contentDescription = description },
            enabled = enabled,
            textStyle = glassFieldTextStyle(),
            cursorBrush = SolidColor(NyxTheme.colors.content),
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            visualTransformation = visualTransformation,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
        )
    }
}

/**
 * The field over a [TextFieldState], for text that must stay in the field's own buffer instead of a
 * `String` a screen holds, such as a recovery phrase. [multiLine] gives it room for [minLines] to
 * [maxLines] lines and takes pasted text with line breaks.
 */
@Composable
fun GlassTextField(
    state: TextFieldState,
    label: String,
    modifier: Modifier = Modifier,
    fieldModifier: Modifier = Modifier,
    isError: Boolean = false,
    supportingText: String? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    enabled: Boolean = true,
    multiLine: Boolean = false,
    minLines: Int = 3,
    maxLines: Int = 6,
) {
    GlassFieldFrame(
        label = label,
        showsLabel = state.text.isEmpty(),
        modifier = modifier,
        isError = isError,
        supportingText = supportingText,
    ) {
        BasicTextField(
            state = state,
            modifier = fieldModifier.fillMaxWidth().semantics { contentDescription = label },
            enabled = enabled,
            textStyle = glassFieldTextStyle(),
            cursorBrush = SolidColor(NyxTheme.colors.content),
            keyboardOptions = keyboardOptions,
            lineLimits = if (multiLine) {
                TextFieldLineLimits.MultiLine(minHeightInLines = minLines, maxHeightInLines = maxLines)
            } else {
                TextFieldLineLimits.SingleLine
            },
        )
    }
}

@Composable
private fun glassFieldTextStyle() = MaterialTheme.typography.bodyLarge.copy(color = NyxTheme.colors.content)

@Composable
private fun GlassFieldFrame(
    label: String,
    showsLabel: Boolean,
    modifier: Modifier,
    isError: Boolean,
    supportingText: String?,
    leadingIcon: NyxGlyph? = null,
    trailing: (@Composable () -> Unit)? = null,
    field: @Composable () -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .glassFill(GlassFieldShape, rimBrush = if (isError) SolidColor(NyxTheme.colors.errorText) else null)
                .padding(horizontal = Dimensions.paddingMedium, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (leadingIcon != null) {
                NyxIcon(
                    glyph = leadingIcon,
                    contentDescription = null,
                    tint = NyxTheme.colors.contentSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (showsLabel) {
                    Text(text = label, style = MaterialTheme.typography.bodyLarge, color = NyxTheme.colors.contentHint)
                }
                field()
            }
            trailing?.invoke()
        }
        if (supportingText != null) {
            Text(
                text = supportingText,
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) NyxTheme.colors.errorText else NyxTheme.colors.contentSecondary,
                modifier = Modifier
                    .padding(horizontal = Dimensions.paddingMedium)
                    // A reason that appears on Apply or Send moves focus nowhere, so it is spoken
                    .semantics { if (isError) liveRegion = LiveRegionMode.Assertive },
            )
        }
    }
}
