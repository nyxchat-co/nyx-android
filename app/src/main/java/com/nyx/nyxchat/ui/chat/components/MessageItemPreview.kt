package com.nyx.nyxchat.ui.chat.components

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.MyApplicationTheme

/**
 * A slice of conversation rather than a single row: sides, runs and statuses only make sense
 * against each other, and the bugs worth catching here — a bubble that stops flipping under RTL, a status footer that wraps at 1.5x — are all
 * relationships between rows.
 */
@Composable
private fun ConversationSample(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .padding(vertical = Dimensions.spacingMedium),
        verticalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing),
    ) {
        EncryptionNoticeItem()

        DateSeparator(date = TODAY_KEY)

        // Opens a run: the sender label is drawn.
        OtherMessageRow(
            content = "Morning! Did the mediator change land on staging?",
            time = "09:14",
            senderName = "Aleksandra Petrović-Nikolić",
            showSenderName = true,
            startsRun = true,
        )

        // Continues the run: no label.
        OtherMessageRow(
            content = "No rush, just checking before I rebase.",
            time = "09:14",
            startsRun = false,
        )

        OwnMessageRow(
            content = "Yes, deployed last night.",
            time = "09:16",
            status = MessageStatus.READ,
            startsRun = true,
        )

        OwnMessageRow(
            content = "Delivered but not opened yet.",
            time = "09:16",
            status = MessageStatus.DELIVERED,
            startsRun = false,
        )

        OwnMessageRow(
            content = "Reached the server.",
            time = "09:17",
            status = MessageStatus.SENT,
            startsRun = false,
        )

        OwnMessageRow(
            content = "Still on its way out.",
            time = "09:18",
            status = MessageStatus.SENDING,
            startsRun = false,
        )

        OwnMessageRow(
            content = "This one never made it off the device.",
            time = "09:19",
            status = MessageStatus.FAILED,
            startsRun = false,
            onRetryClick = {},
        )
    }
}

@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun ConversationSamplePreview() {
    MyApplicationTheme {
        ConversationSample()
    }
}

/**
 * A long single message on each side, which is where [textBubbleMaxWidth] and the
 * bubble's own wrapping have to hold.
 */
@Preview(name = "Long messages", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Long messages, large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun LongMessagePreview() {
    MyApplicationTheme {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .padding(vertical = Dimensions.spacingMedium),
            verticalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing),
        ) {
            OtherMessageRow(
                content = "The mediator rejects any envelope whose routing key does not match " +
                    "the one it handed out at connection time, which is why the reconnect has " +
                    "to re-resolve the DID document before it retries.",
                time = "23:59",
                senderName = "Mark Anderson",
                showSenderName = true,
                startsRun = true,
            )

            OwnMessageRow(
                content = "Understood — I will move the resolve call above the retry loop so a " +
                    "stale key never survives a reconnect, and add a regression test for it.",
                time = "23:59",
                status = MessageStatus.SENT,
                startsRun = true,
            )
        }
    }
}
