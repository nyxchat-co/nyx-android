package com.nyx.nyxchat.ui.chat.schedule

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions
import kotlinx.coroutines.delay

/**
 * What a scheduled bubble says in place of its time: a clock and "Sends today at 17:00".
 * Once the time has passed and the message still waits, the app was locked or closed at the time,
 * and it says "Will send when you unlock" instead: the send happens at the next unlock.
 *
 * The clock is not a status glyph: it says when, not whether the message has arrived.
 *
 * @param at the time the message is scheduled for, epoch millis
 * @param tint the colour of the clock and the words
 */
@Composable
internal fun ScheduledMeta(at: Long, tint: Color, modifier: Modifier = Modifier) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // The words change when the time comes, with the row still on screen
    LaunchedEffect(at) {
        val wait = at - System.currentTimeMillis()
        if (wait > 0) delay(wait)
        now = System.currentTimeMillis()
    }
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing),
    ) {
        NyxIcon(
            glyph = NyxIcons.Clock,
            // The words beside it say it
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(Dimensions.statusIconSize),
        )
        Text(
            text = if (at <= now) stringResource(R.string.schedule_sends_when_unlocked) else sendsAtText(at, now),
            style = MaterialTheme.typography.bodySmall,
            color = tint,
        )
    }
}
