package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.theme.NyxTheme
import org.jetbrains.skia.FilterBlurMode
import org.jetbrains.skia.MaskFilter

/** The blurred mist behind the unlock screen; the blur radius is turned into the sigma Skia takes, as Android does for its mask filter. */
@Composable
fun BlueMist(
    modifier: Modifier = Modifier,
    width: Dp = 185.dp,
    height: Dp = 60.dp,
    color: Color = NyxTheme.colors.mist,
    alpha: Float = 0.3f,
    blurRadius: Dp = 75.dp,
    cornerRadius: Dp = 50.dp,
) {
    Box(
        modifier = modifier
            .size(width = width, height = height)
            .drawBehind {
                drawIntoCanvas { canvas ->
                    val paint = Paint()
                    paint.asFrameworkPaint().apply {
                        this.color = color.copy(alpha = alpha).toArgb()
                        maskFilter = MaskFilter.makeBlur(FilterBlurMode.NORMAL, blurRadius.toPx() * 0.57735f + 0.5f)
                    }
                    canvas.drawRoundRect(0f, 0f, size.width, size.height, cornerRadius.toPx(), cornerRadius.toPx(), paint)
                }
            },
    )
}
