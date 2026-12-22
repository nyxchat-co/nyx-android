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

/**
 * Blue mist background effect component
 * Creates a blurred gradient effect with customizable size and opacity
 */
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
                    val frameworkPaint = paint.asFrameworkPaint()

                    // Apply blur effect
                    frameworkPaint.color = color.copy(alpha = alpha).toArgb()
                    frameworkPaint.maskFilter = android.graphics.BlurMaskFilter(
                        blurRadius.toPx(),
                        android.graphics.BlurMaskFilter.Blur.NORMAL,
                    )

                    canvas.drawRoundRect(
                        left = 0f,
                        top = 0f,
                        right = size.width,
                        bottom = size.height,
                        radiusX = cornerRadius.toPx(),
                        radiusY = cornerRadius.toPx(),
                        paint = paint,
                    )
                }
            },
    )
}
