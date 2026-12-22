package com.nyx.nyxchat.ui.chat.components

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
private fun ChatStatusBannerPreview() {
    MyApplicationTheme {
        Column(
            modifier = Modifier.background(MaterialTheme.colorScheme.background),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
        ) {
            ChatStatusBanner(isWhistlePending = false, isWhistleClosed = false, isGroupLeft = true)
            ChatStatusBanner(isWhistlePending = false, isWhistleClosed = false, isGroupLeft = true, isGroupRemoved = true)
            ChatStatusBanner(isWhistlePending = false, isWhistleClosed = true, isGroupLeft = false)
            ChatStatusBanner(isWhistlePending = true, isWhistleClosed = false, isGroupLeft = false)
        }
    }
}
