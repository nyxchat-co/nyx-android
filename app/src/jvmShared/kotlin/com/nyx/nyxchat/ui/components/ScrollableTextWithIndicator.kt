package com.nyx.nyxchat.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.theme.NyxTheme

@Composable
fun ScrollableTextWithIndicator(
    text: String,
    modifier: Modifier = Modifier,
    textStyle: TextStyle = TextStyle(),
    scrollbarColor: Color = NyxTheme.colors.content.copy(alpha = 0.25f),
    scrollbarWidth: Dp = 5.dp,
    containerHeight: Dp = 355.dp,
) {
    val scrollState = rememberScrollState()

    Text(
        text = text,
        style = textStyle,
        modifier =
        modifier
            .verticalScrollbar(scrollState, scrollbarWidth, scrollbarColor)
            .verticalScroll(scrollState)
            .padding(end = scrollbarWidth + 8.dp),
    )
}

@Composable
fun Modifier.verticalScrollbar(
    state: ScrollState,
    scrollbarWidth: Dp = 5.dp,
    color: Color = NyxTheme.colors.content.copy(alpha = 0.25f),
): Modifier {
    val alpha by animateFloatAsState(
        targetValue = if (state.isScrollInProgress) 1f else 0f,
        animationSpec = tween(400, delayMillis = if (state.isScrollInProgress) 0 else 700),
    )

    return this then
        Modifier.drawWithContent {
            drawContent()

            val viewHeight = state.viewportSize.toFloat()
            val contentHeight = state.maxValue + viewHeight

            if (contentHeight > viewHeight && alpha > 0f) {
                val scrollbarHeight = (viewHeight * (viewHeight / contentHeight)).coerceIn(10.dp.toPx()..viewHeight)
                val variableZone = viewHeight - scrollbarHeight
                val scrollbarYoffset =
                    if (state.maxValue > 0) {
                        (state.value.toFloat() / state.maxValue) * variableZone
                    } else {
                        0f
                    }

                drawRoundRect(
                    cornerRadius = CornerRadius(scrollbarWidth.toPx() / 2, scrollbarWidth.toPx() / 2),
                    color = color,
                    topLeft = Offset(this.size.width - scrollbarWidth.toPx() - 20.dp.toPx(), scrollbarYoffset),
                    size = Size(scrollbarWidth.toPx(), scrollbarHeight),
                    alpha = alpha,
                )
            }
        }
}
