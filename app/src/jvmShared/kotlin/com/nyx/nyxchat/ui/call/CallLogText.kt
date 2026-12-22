package com.nyx.nyxchat.ui.call

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.model.ConversationCall
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcons

/** The string for a finished call, as the history shows it. A call nobody took is "Unanswered" going out and "Missed" coming in, and a failed one is never labelled as such. */
fun callOutcomeTextRes(direction: CallDirection, outcome: CallOutcome): Int {
    val incoming = direction == CallDirection.INCOMING
    return when (outcome) {
        CallOutcome.MISSED, CallOutcome.CANCELLED, CallOutcome.FAILED -> if (incoming) R.string.call_log_missed else R.string.call_log_unanswered
        CallOutcome.DECLINED -> R.string.call_log_declined
        CallOutcome.BUSY -> R.string.call_log_busy
        else -> if (incoming) R.string.call_log_incoming else R.string.call_log_outgoing
    }
}

@Composable
fun callOutcomeText(direction: CallDirection, outcome: CallOutcome): String = stringResource(callOutcomeTextRes(direction, outcome))

@Composable
fun callMediaText(media: CallMedia): String = stringResource(if (media == CallMedia.VIDEO) R.string.call_video_call else R.string.call_voice_call)

/** "2:05", or "1:02:05" from an hour on, for a talk time; null when the call was never answered. */
fun callDurationText(durationMs: Long?): String? = durationMs?.let {
    val seconds = it / 1000
    if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60) else "%d:%02d".format(seconds / 60, seconds % 60)
}

/** The glyph a chat row shows for its newest [call]: the camera for a video call, else the direction and outcome one. */
fun callRowGlyph(call: ConversationCall): NyxGlyph = if (call.media == CallMedia.VIDEO) NyxIcons.Video else callOutcomeGlyph(call.direction, call.outcome)

/** The glyph that alone tells a call's direction and outcome. */
fun callOutcomeGlyph(direction: CallDirection, outcome: CallOutcome): NyxGlyph {
    val incoming = direction == CallDirection.INCOMING
    return when {
        outcome == CallOutcome.DECLINED -> NyxIcons.PhoneOff
        !incoming -> NyxIcons.PhoneOutgoing
        outcome == CallOutcome.ANSWERED || outcome == CallOutcome.IN_PROGRESS -> NyxIcons.PhoneIncoming
        else -> NyxIcons.PhoneX
    }
}
