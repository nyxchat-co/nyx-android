package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked

@Composable
fun FlatButton(
    text: String,
    onClick: () -> Unit,
    size: ButtonSize,
    modifier: Modifier = Modifier,
    fillMaxWidth: Boolean = false,
    enabled: Boolean = true,
    fitOneLine: Boolean = false,
) {
    val ring = Dimensions.buttonRingInset
    val shape = RoundedCornerShape(50.dp)
    // The same layers as a GlassButton: the size's whole height with the ring inset around the
    // grey body, so the body is as tall as the white pill of a primary button next to it.
    Box(
        modifier = (if (fillMaxWidth) modifier.fillMaxWidth() else modifier)
            .heightIn(min = size.height)
            .padding(ring)
            .clip(shape)
            .grayFill(shape, if (enabled) GrayTone.Button else GrayTone.Muted)
            // Disabled, it still keeps the tap from the content a floating button lies over
            .pointerInput(Unit) {}
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(size.horizontalPadding, size.verticalPadding),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = size.textStyle.tracked(),
            color = if (enabled) NyxTheme.colors.content else NyxTheme.colors.content.copy(alpha = 0.25f),
            maxLines = if (fitOneLine) 1 else Int.MAX_VALUE,
            overflow = if (fitOneLine) TextOverflow.Ellipsis else TextOverflow.Clip,
            autoSize = if (fitOneLine) TextAutoSize.StepBased(size.minTextSize, size.textStyle.fontSize, 0.5.sp) else null,
        )
    }
}
