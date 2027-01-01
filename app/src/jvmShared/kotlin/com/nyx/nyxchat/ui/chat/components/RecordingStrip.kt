package com.nyx.nyxchat.ui.chat.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.chat.ChatVoice
import com.nyx.nyxchat.ui.chat.LocalChatLook
import com.nyx.nyxchat.ui.chat.formatPlaybackTime
import com.nyx.nyxchat.ui.components.rememberMotionReduced
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme

private val BarPitch = 6.dp
private val ItemGap = 10.dp

/** The fewest bars the waveform keeps before the cue leaves its line. */
private const val LEAST_BARS = 6
private val TimerText = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp, fontFeatureSettings = "tnum")

/**
 * A voice recording under way in the composer.
 *
 * @property levels how loud it has been so far, oldest first
 * @property locked it goes on by itself; until then the mic is held
 * @property slide how far the held mic has been slid towards cancelling, from 0 to 1
 */
class RecordingUi(val elapsedMs: Long, val levels: List<Int>, val locked: Boolean, val slide: Float, val onDiscard: () -> Unit)

/**
 * What stands in the composer's field while a voice note records (`docs/protocols/attachments.md`, "On the device"): its length and how
 * loud it has been. While the mic is held, the cue says that a slide cancels it; once it is locked the hand is free, and a button deletes it.
 * Where large text leaves the waveform too little room beside the cue, the cue takes a line of its own.
 */
@Composable
fun RecordingStrip(recording: RecordingUi, modifier: Modifier = Modifier) {
    val colors = NyxTheme.colors
    val leading: @Composable () -> Unit = {
        if (recording.locked) {
            Box(
                modifier = Modifier.size(Dimensions.minTouchTarget).clip(CircleShape).clickable(role = Role.Button, onClick = recording.onDiscard),
                contentAlignment = Alignment.Center,
            ) {
                NyxIcon(NyxIcons.Trash, stringResource(R.string.attachment_voice_record_cancel), tint = colors.content, modifier = Modifier.size(20.dp))
            }
        }
        LocalChatLook.current.recordingDot()
        // A locked recording goes on by itself, which is said
        val lockedState = stringResource(R.string.attachment_voice_locked)
        Text(formatPlaybackTime(recording.elapsedMs), Modifier.semantics { if (recording.locked) stateDescription = lockedState }, style = TimerText, color = colors.content)
    }
    val waveform: @Composable () -> Unit = {
        BoxWithConstraints(Modifier.padding(vertical = 10.dp)) {
            // As many bars as fit, the newest of the recording; what is still to come stands faded, so they fill as it goes
            val bars = (maxWidth / BarPitch).toInt().coerceIn(1, ChatVoice.VOICE_LEVEL_BARS)
            val shown = recording.levels.takeLast(bars)
            WaveformBars(levels = shown + List(bars - shown.size) { 0 }, progress = shown.size.toFloat() / bars, onBubble = colors.content)
        }
    }
    val cue: @Composable () -> Unit = { if (!recording.locked) SlideToCancelCue(recording.slide) }
    Layout(contents = listOf(leading, waveform, cue), modifier = modifier) { (before, bars, after), constraints ->
        val gap = ItemGap.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val start = before.map { it.measure(loose) }
        val room = constraints.maxWidth - start.sumOf { it.width + gap }
        val cueMeasured = after.firstOrNull()?.measure(loose)
        val cueWidth = after.firstOrNull()?.maxIntrinsicWidth(constraints.maxHeight)
        val beside = cueWidth == null || cueWidth + gap + (BarPitch * LEAST_BARS).roundToPx() <= room
        val cueRoom = if (beside && cueMeasured != null) cueMeasured.width + gap else 0
        val wave = bars.single().measure(Constraints.fixedWidth((room - cueRoom).coerceAtLeast(0)))
        val line = maxOf(wave.height, start.maxOf { it.height }, if (beside) cueMeasured?.height ?: 0 else 0)
        // On a line of its own the cue keeps off the field's edge
        val below = if (beside) 0 else (cueMeasured?.height ?: 0) + gap
        layout(constraints.maxWidth, line + below) {
            var x = 0
            (start + wave).forEach {
                it.placeRelative(x, (line - it.height) / 2)
                x += it.width + gap
            }
            cueMeasured?.let { it.placeRelative(constraints.maxWidth - it.width, if (beside) (line - it.height) / 2 else line) }
        }
    }
}

/** The phone's red dot, which pulses; with the system's animations off it stands solid. */
@Composable
internal fun PulsingRecordingDot() {
    val dot = Modifier.size(Dimensions.composerRecordingDotSize)
    val color = MaterialTheme.colorScheme.error
    // A loop that cannot run would leave the dot dark
    if (rememberMotionReduced()) {
        Box(dot.background(color, CircleShape))
        return
    }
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
    Box(dot.graphicsLayer { alpha = pulse }.background(color, CircleShape))
}

/** The cue that a slide towards the start edge cancels the recording, fading as the slide goes on ([slideProgress], 0 to 1). */
@Composable
private fun SlideToCancelCue(slideProgress: Float) {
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
