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
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.MyApplicationTheme

@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun ComposerLinkPreviewPreview() {
    MyApplicationTheme {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .padding(vertical = Dimensions.spacingMedium),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
        ) {
            // Loading: the host and a progress mark, no title yet
            ComposerLinkPreview(host = "example.org", title = null, description = null, onDismiss = {})
            ComposerLinkPreview(
                host = "example.org",
                title = "How a newsroom keeps its sources safe when the network cannot be trusted",
                description = "A walk through the threat model, the tools, and the habits that matter more than the tools.",
                onDismiss = {},
            )
            ComposerLinkPreview(host = "example.org", title = "Short", description = null, onDismiss = {})
        }
    }
}
