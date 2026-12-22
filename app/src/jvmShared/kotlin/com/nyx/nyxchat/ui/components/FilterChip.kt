package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked

/** A filter in a row: a glass button while it is on, a muted gray pill while it is off. */
@Composable
fun FilterChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    fillMaxWidth: Boolean = false,
) {
    if (selected) {
        GlassButton(
            text = text,
            onClick = onClick,
            modifier = modifier,
            fillMaxWidth = fillMaxWidth,
            icon = null,
            size = ButtonSize.Chip,
            fitOneLine = fillMaxWidth,
        )
    } else {
        val shape = RoundedCornerShape(50.dp)
        Box(
            modifier = modifier
                .padding(Dimensions.buttonRingInset)
                .then(if (fillMaxWidth) Modifier.fillMaxWidth() else Modifier)
                .clip(shape)
                .grayFill(shape, GrayTone.Muted)
                .clickable(onClick = onClick)
                .padding(horizontal = Dimensions.chipHorizontalPadding, vertical = Dimensions.chipVerticalPadding),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                fontSize = 16.sp,
                fontFamily = BricolageGrotesque,
                fontWeight = FontWeight.Normal,
                color = NyxTheme.colors.contentSecondary,
                letterSpacing = tracked((-0.8).sp),
                maxLines = 1,
                autoSize = if (fillMaxWidth) TextAutoSize.StepBased(minFontSize = 11.sp, maxFontSize = 16.sp, stepSize = 0.5.sp) else null,
            )
        }
    }
}
