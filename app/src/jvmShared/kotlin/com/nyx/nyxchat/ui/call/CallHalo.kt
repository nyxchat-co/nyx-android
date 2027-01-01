package com.nyx.nyxchat.ui.call

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.ui.components.AvatarImage
import com.nyx.nyxchat.ui.theme.NyxTheme

private const val RIPPLE_COUNT = 3
private const val RIPPLE_PERIOD_MS = 2_400
private const val RIPPLE_STAGGER_MS = 800
private const val RIPPLE_START_ALPHA = 0.22f
private const val RIPPLE_FADE_MS = 300

private val RippleReach = 72.dp
private val StaticRingOffsets = listOf(24.dp, 48.dp, 72.dp)
private val StaticRingAlphas = listOf(0.18f, 0.12f, 0.07f)
internal val AvatarSize = 96.dp
internal val HaloRadius = AvatarSize / 2 + RippleReach

/** Whether rings run out from the avatar: the call rings here, or waits for the other side to answer. */
internal val CallState.ripples: Boolean get() = ringsAloud || phase == CallPhase.PREPARING || phase == CallPhase.OFFERED

/** The avatar of a call, [size] wide, in the middle of the room its rings take. */
@Composable
internal fun AvatarHalo(title: String, seed: String, avatar: AvatarRef?, ripples: Boolean, reducedMotion: Boolean, size: Dp = AvatarSize) {
    val fade by animateFloatAsState(if (ripples) 1f else 0f, tween(RIPPLE_FADE_MS, easing = LinearEasing), label = "ripples")
    Box(modifier = Modifier.size(size + RippleReach * 2), contentAlignment = Alignment.Center) {
        if (fade > 0f) {
            if (reducedMotion) StaticRings(size, fade) else Ripples(size, fade)
        }
        AvatarImage(name = title, seed = seed, avatar = avatar, size = size, cornerRadius = size / 2, contentDescription = null)
    }
}

@Composable
private fun Ripples(size: Dp, fade: Float) {
    val color = NyxTheme.colors.content
    val transition = rememberInfiniteTransition(label = "ripples")
    val progress = List(RIPPLE_COUNT) { index ->
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(RIPPLE_PERIOD_MS, easing = LinearEasing), RepeatMode.Restart, StartOffset(index * RIPPLE_STAGGER_MS)),
            label = "ripple$index",
        )
    }
    Canvas(modifier = Modifier.fillMaxSize()) {
        progress.filter { it.value > 0f }.forEach { ripple ->
            drawCircle(
                color = color.copy(alpha = RIPPLE_START_ALPHA * (1f - ripple.value) * fade),
                radius = (size / 2 + RippleReach * ripple.value).toPx(),
                style = Stroke(width = 1.dp.toPx()),
            )
        }
    }
}

@Composable
private fun StaticRings(size: Dp, fade: Float) {
    val color = NyxTheme.colors.content
    Canvas(modifier = Modifier.fillMaxSize()) {
        StaticRingOffsets.forEachIndexed { index, offset ->
            drawCircle(color = color.copy(alpha = StaticRingAlphas[index] * fade), radius = (size / 2 + offset).toPx(), style = Stroke(width = 1.dp.toPx()))
        }
    }
}
