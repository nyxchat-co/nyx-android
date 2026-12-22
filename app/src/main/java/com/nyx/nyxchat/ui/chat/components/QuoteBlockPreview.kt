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
import com.nyx.nyxchat.domain.model.ReplyKind
import com.nyx.nyxchat.ui.chat.QuoteUi
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.MyApplicationTheme

private fun quote(kind: ReplyKind, text: String?, available: Boolean = true, isOwn: Boolean = false) = QuoteUi(targetId = "orig", senderId = "did:key:zAna", isOwn = isOwn, kind = kind, text = text, available = available)

/**
 * The quote inside both bubbles, the cases that change its shape: text clamped to two lines, a
 * photo with and without a caption, a voice note, a file, and an original that is gone.
 */
@Composable
private fun QuoteSample(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .padding(vertical = Dimensions.spacingMedium),
        verticalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing),
    ) {
        OtherMessageRow(
            content = "Sounds good, see you there.",
            time = "09:14",
            senderName = "Aleksandra Petrović-Nikolić",
            showSenderName = true,
            startsRun = true,
            quote = quote(
                ReplyKind.TEXT,
                "Are we still on for lunch tomorrow? I can book the place by the river if you want, " +
                    "and we can walk back through the park afterwards.",
                isOwn = true,
            ),
            quoteAuthor = "You",
        )

        OwnMessageRow(
            content = "Lovely picture.",
            time = "09:16",
            status = MessageStatus.SENT,
            startsRun = true,
            quote = quote(ReplyKind.IMAGE, "Sunset from the roof"),
            quoteAuthor = "Aleksandra Petrović-Nikolić",
        )

        OwnMessageRow(
            content = "Got it.",
            time = "09:17",
            status = MessageStatus.SENT,
            startsRun = false,
            quote = quote(ReplyKind.VOICE, null),
            quoteAuthor = "Aleksandra Petrović-Nikolić",
        )

        OtherMessageRow(
            content = "Thanks.",
            time = "09:18",
            startsRun = false,
            quote = quote(ReplyKind.FILE, "contract_v2.pdf", isOwn = true),
            quoteAuthor = "You",
        )

        OwnMessageRow(
            content = "Which one?",
            time = "09:19",
            status = MessageStatus.SENT,
            startsRun = false,
            quote = quote(ReplyKind.TEXT, null, available = false),
            quoteAuthor = "Aleksandra Petrović-Nikolić",
        )
    }
}

@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun QuoteBlockPreview() {
    MyApplicationTheme {
        QuoteSample()
    }
}
