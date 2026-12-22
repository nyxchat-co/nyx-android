/*
 * Copyright 2023 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 *
 * Ported from Signal-Android: the lock drop target of microphone_recorder_view.xml (40x64dp, 20dp corners,
 * lock 24dp 10dp from the top, chevron 18dp 6dp below it) and LockDropTarget in MicrophoneRecorderView.java
 * (200 ms, decelerate, after a 400 ms delay). https://github.com/signalapp/Signal-Android
 */
package com.nyx.nyxchat.ui.chat.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.theme.Dimensions

/** Android's DecelerateInterpolator at its default factor: fast at first, slowing to rest. */
internal val DecelerateEasing = Easing { fraction -> 1f - (1f - fraction) * (1f - fraction) }

private val LOCK_PILL_ELEVATION = 4.dp
private val LOCK_GLYPH_SIZE = 16.dp

// The padlock sits where the pill's final circle centres it
private val LOCK_GLYPH_TOP = (Dimensions.composerVoiceLockPillWidth - LOCK_GLYPH_SIZE) / 2
private val CHEVRON_TOP = 2.dp
private val CHEVRON_SIZE = 10.dp
private const val SECONDARY_ICON_ALPHA = 0.6f
private const val PILL_FILL_ALPHA = 0.08f

internal const val LOCK_ICON_CROSSFADE_MS = 150
private const val CHEVRON_GONE_AT = 0.5f

/** What the pill looks like at a point of the upward drag: its [height] and the [chevronAlpha], and whether the padlock is [closed]. */
internal data class LockPillMotion(val height: Dp, val chevronAlpha: Float, val closed: Boolean)

/**
 * The pill at [progress] of the drag towards the lock, from 0 to 1: its top stays and its bottom end follows the finger up, so it
 * shortens linearly from [fullHeight] to a circle ([width] high) at the lock distance; the chevron fades out by half of that so it
 * never meets the padlock. The padlock stays open until [locked].
 */
internal fun lockPillMotion(progress: Float, locked: Boolean, fullHeight: Dp, width: Dp): LockPillMotion {
    val p = progress.coerceIn(0f, 1f)
    return LockPillMotion(
        height = fullHeight + (width - fullHeight) * p,
        chevronAlpha = (1f - p / CHEVRON_GONE_AT).coerceIn(0f, 1f),
        closed = locked,
    )
}

/**
 * The pill that waits above a held mic and runs down behind it to its centre: a neutral rounded body with a shadow, holding a lock and a chevron
 * under it. It is as the surface and on-surface colours make it, so it reads the same in light and dark.
 */
@Composable
internal fun VoiceLockPill(modifier: Modifier = Modifier, motion: LockPillMotion = LockPillMotion(Dimensions.composerVoiceLockPillHeight, 1f, false)) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(percent = 50)
    val tint = ColorFilter.tint(scheme.onSurface.copy(alpha = SECONDARY_ICON_ALPHA))
    Column(
        modifier = modifier
            // Required: the mic's box is smaller than the pill, and its constraints would cap the height
            .requiredSize(Dimensions.composerVoiceLockPillWidth, motion.height)
            .shadow(LOCK_PILL_ELEVATION, shape)
            .background(scheme.onSurface.copy(alpha = PILL_FILL_ALPHA).compositeOver(scheme.surface), shape),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Crossfade(
            targetState = motion.closed,
            animationSpec = tween(LOCK_ICON_CROSSFADE_MS),
            label = "voiceLockIcon",
        ) { closed ->
            Image(
                painter = painterResource(if (closed) R.drawable.ic_voice_lock else R.drawable.ic_voice_lock_open),
                contentDescription = null,
                colorFilter = tint,
                modifier = Modifier.padding(top = LOCK_GLYPH_TOP).size(LOCK_GLYPH_SIZE),
            )
        }
        Image(
            painter = painterResource(R.drawable.ic_voice_lock_chevron),
            contentDescription = null,
            colorFilter = tint,
            modifier = Modifier.padding(top = CHEVRON_TOP).size(CHEVRON_SIZE).alpha(motion.chevronAlpha),
        )
    }
}
