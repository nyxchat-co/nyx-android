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
import com.nyx.nyxchat.domain.model.ReplyKind
import com.nyx.nyxchat.domain.model.ReplyTo
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.MyApplicationTheme

@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun ReplyBarPreview() {
    MyApplicationTheme {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .padding(vertical = Dimensions.spacingMedium),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
        ) {
            ReplyBar(
                replyTo = ReplyTo("a", "did:key:zAna", ReplyKind.TEXT, "Are we still on for lunch tomorrow? I can book the place by the river."),
                author = "Aleksandra Petrović-Nikolić",
                onCancel = {},
            )
            ReplyBar(
                replyTo = ReplyTo("b", "did:key:zMe", ReplyKind.IMAGE, "Sunset from the roof"),
                author = "You",
                onCancel = {},
            )
            ReplyBar(
                replyTo = ReplyTo("c", "did:key:zAna", ReplyKind.VOICE),
                author = "Aleksandra Petrović-Nikolić",
                onCancel = {},
            )
        }
    }
}
