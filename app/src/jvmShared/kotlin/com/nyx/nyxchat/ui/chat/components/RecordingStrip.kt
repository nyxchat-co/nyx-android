package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.chat.ChatVoice
import com.nyx.nyxchat.ui.chat.RecordingUi
import com.nyx.nyxchat.ui.chat.formatPlaybackTime
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme

private val BarPitch = 6.dp
private val TimerText = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp, fontFeatureSettings = "tnum")

/**
 * A recording in the composer: its length and how loud it has been. While the mic is held, the cue says that a slide cancels it; once it is
 * locked the hand is free, and a button deletes it.
 */
@Composable
internal fun RowScope.RecordingStrip(recording: RecordingUi) {
    val colors = NyxTheme.colors
    if (recording.locked) {
        Box(
            modifier = Modifier.size(Dimensions.minTouchTarget).clip(CircleShape).clickable(role = Role.Button, onClick = recording.onDiscard),
            contentAlignment = Alignment.Center,
        ) {
            NyxIcon(NyxIcons.Trash, stringResource(R.string.attachment_voice_record_cancel), tint = colors.content, modifier = Modifier.size(20.dp))
        }
    }
    Box(Modifier.size(10.dp).background(colors.errorText, CircleShape))
    // Said as the phone's locked bar says it: the recording goes on by itself
    val lockedState = stringResource(R.string.attachment_voice_locked)
    Text(formatPlaybackTime(recording.elapsedMs), Modifier.semantics { if (recording.locked) stateDescription = lockedState }, style = TimerText, color = colors.content)
    BoxWithConstraints(Modifier.weight(1f).padding(vertical = 10.dp)) {
        // As many bars as fit, the newest of the recording; what is still to come stands faded, so they fill as it goes
        val bars = (maxWidth / BarPitch).toInt().coerceIn(1, ChatVoice.VOICE_LEVEL_BARS)
        val shown = recording.levels.takeLast(bars)
        WaveformBars(levels = shown + List(bars - shown.size) { 0 }, progress = shown.size.toFloat() / bars, onBubble = colors.content)
    }
    if (!recording.locked) SlideToCancelCue(recording.slide)
}
