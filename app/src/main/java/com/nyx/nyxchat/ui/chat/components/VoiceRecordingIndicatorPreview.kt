package com.nyx.nyxchat.ui.chat.components

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.MyApplicationTheme

/**
 * The pill's content while recording: just started, a few minutes in, half slid towards cancelling,
 * and at the 30-minute limit, where the time is at its widest and large text has to cut the cue.
 */
@Composable
private fun VoiceRecordingIndicatorSample(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(Dimensions.paddingMedium),
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
    ) {
        listOf(0L to 0f, 187_000L to 0f, 42_000L to 0.5f, 1_800_000L to 0f).forEach { (elapsedMs, slide) ->
            VoiceRecordingIndicator(
                elapsedMs = elapsedMs,
                slideProgress = slide,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = Dimensions.minTouchTarget)
                    .padding(horizontal = Dimensions.paddingMedium),
            )
        }
    }
}

@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun VoiceRecordingIndicatorPreview() {
    MyApplicationTheme {
        VoiceRecordingIndicatorSample()
    }
}
