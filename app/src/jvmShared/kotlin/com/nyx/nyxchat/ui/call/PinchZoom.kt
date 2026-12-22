package com.nyx.nyxchat.ui.call

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.toSize
import kotlin.math.exp

internal const val MAX_ZOOM = 5f
private const val WHEEL_ZOOM_PER_NOTCH = 0.1f

/** The scale and the shift of a picture that is zoomed about its centre. */
internal data class Zoom(val scale: Float = 1f, val offset: Offset = Offset.Zero) {

    /** Zooms by [factor] about [focus] (a point of the box, from its centre) and moves by [pan]; the picture never leaves the box of [size] and never shrinks below it. */
    fun transformed(focus: Offset, pan: Offset, factor: Float, size: Size): Zoom {
        val next = (scale * factor).coerceIn(1f, MAX_ZOOM)
        val ratio = next / scale
        val moved = offset * ratio + focus * (1 - ratio) + pan
        val reach = Offset(size.width * (next - 1) / 2, size.height * (next - 1) / 2)
        return Zoom(next, Offset(moved.x.coerceIn(-reach.x, reach.x), moved.y.coerceIn(-reach.y, reach.y)))
    }
}

/** Pinch and the mouse wheel zoom [content] in, a drag moves it, a double tap puts it back. */
@Composable
internal fun PinchZoom(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    var zoom by remember { mutableStateOf(Zoom()) }
    var size by remember { mutableStateOf(Size.Zero) }
    Box(
        modifier = modifier
            .clipToBounds()
            .onSizeChanged { size = it.toSize() }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { zoom = Zoom() }) }
            .pointerInput(Unit) {
                detectTransformGestures { centroid, pan, factor, _ ->
                    zoom = zoom.transformed(centroid - Offset(size.width / 2, size.height / 2), pan, factor, size)
                }
            }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type != PointerEventType.Scroll) continue
                        val change = event.changes.first()
                        val factor = exp(-change.scrollDelta.y * WHEEL_ZOOM_PER_NOTCH)
                        zoom = zoom.transformed(change.position - Offset(size.width / 2, size.height / 2), Offset.Zero, factor, size)
                        change.consume()
                    }
                }
            },
    ) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                scaleX = zoom.scale
                scaleY = zoom.scale
                translationX = zoom.offset.x
                translationY = zoom.offset.y
            },
        ) { content() }
    }
}
