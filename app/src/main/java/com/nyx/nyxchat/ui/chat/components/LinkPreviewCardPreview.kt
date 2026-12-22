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
import com.nyx.nyxchat.ui.chat.LinkPreviewUi
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.MyApplicationTheme

private val preview = LinkPreviewUi(
    url = "https://example.org/articles/how-we-keep-sources-safe",
    title = "How a newsroom keeps its sources safe when the network cannot be trusted",
    description = "A walk through the threat model, the tools, and the habits that matter more than the tools.",
    host = "example.org",
    hasThumb = false,
)

@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun LinkPreviewCardPreview() {
    MyApplicationTheme {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .padding(vertical = Dimensions.spacingMedium),
            verticalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing),
        ) {
            OtherMessageRow(
                content = "Have you seen this? https://example.org/articles/how-we-keep-sources-safe",
                time = "09:14",
                senderName = "Aleksandra Petrović-Nikolić",
                showSenderName = true,
                startsRun = true,
                preview = preview,
                messageId = "preview-1",
            )
            OwnMessageRow(
                content = "Yes, example.org again. See https://example.org/short",
                time = "09:16",
                status = MessageStatus.DELIVERED,
                startsRun = true,
                preview = preview.copy(description = null, title = "Short"),
                messageId = "preview-2",
            )
            LinkPreviewCard(
                preview = preview,
                messageId = "preview-3",
                onBubble = MaterialTheme.colorScheme.onSurface,
                onClick = {},
                modifier = Modifier.padding(horizontal = Dimensions.contentPaddingHorizontal),
            )
        }
    }
}
