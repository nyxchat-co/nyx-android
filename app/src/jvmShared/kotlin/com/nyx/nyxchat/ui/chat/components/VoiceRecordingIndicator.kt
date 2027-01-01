package com.nyx.nyxchat.ui.chat.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.chat.formatPlaybackTime
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions

/**
 * What the composer pill shows in place of the field while a voice note is recorded
 * (`docs/protocols/attachments.md`, "On the device"): a pulsing red dot in the theme's error colour, the time so far as m:ss,
 * and the cue to slide towards the start edge to cancel. The cue fades as the finger slides
 * ([slideProgress], 0 to 1), so the cancel can be seen coming. A [locked] recording has no cue,
 * and leaves the room to the caller's Cancel. The caller supplies the pill and the controls around it.
 */
@Composable
fun VoiceRecordingIndicator(
    elapsedMs: Long,
    modifier: Modifier = Modifier,
    slideProgress: Float = 0f,
    locked: Boolean = false,
) {
    val lockedState = stringResource(R.string.attachment_voice_locked)
    val pulse by rememberInfiniteTransition(label = "voiceDotPulse").animateFloat(
        initialValue = 0f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            keyframes {
                durationMillis = DOT_PULSE_MS
                0f at 0 using LinearEasing
                1f at DOT_PULSE_MS / 5 using LinearEasing
                1f at DOT_PULSE_MS * 3 / 5 using LinearEasing
                0f at DOT_PULSE_MS * 4 / 5 using LinearEasing
                0f at DOT_PULSE_MS
            },
        ),
        label = "voiceDotAlpha",
    )
    Row(
        modifier = if (locked) modifier.semantics(mergeDescendants = true) { stateDescription = lockedState } else modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
    ) {
        Box(
            modifier = Modifier
                .size(Dimensions.composerRecordingDotSize)
                .graphicsLayer { alpha = pulse }
                .background(MaterialTheme.colorScheme.error, CircleShape),
        )
        Text(
            text = formatPlaybackTime(elapsedMs),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
        )
        if (locked) {
            Spacer(Modifier.weight(1f))
        } else {
            // At the end edge, and cut rather than pushing the time out when large text needs the room
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterEnd,
            ) {
                SlideToCancelCue(slideProgress)
            }
        }
    }
}

/** The cue that a slide towards the start edge cancels the recording, fading as the slide goes on ([slideProgress], 0 to 1). */
@Composable
internal fun SlideToCancelCue(slideProgress: Float) {
    Row(
        modifier = Modifier.graphicsLayer { alpha = 1f - slideProgress.coerceIn(0f, 1f) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NyxIcon(
            glyph = NyxIcons.ChevronLeft,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onBackground.copy(alpha = AttachmentDefaults.SUPPORTING_ALPHA),
            modifier = Modifier.size(Dimensions.iconSizeSmall),
        )
        Text(
            text = stringResource(R.string.attachment_voice_slide_to_cancel),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = AttachmentDefaults.SUPPORTING_ALPHA),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The red dot's loop, as Signal's: up in the first fifth, held to three fifths, down by four fifths, dark to the end. */
private const val DOT_PULSE_MS = 1000
