package com.nyx.nyxchat.ui.chat.components

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.nyx.nyxchat.ui.theme.MyApplicationTheme

@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun RemoveGroupMemberConfirmationPreview() {
    MyApplicationTheme {
        RemoveGroupMemberConfirmationContent(
            memberName = "Aleksandra Petrović-Nikolić",
            onConfirm = {},
            onDismiss = {},
        )
    }
}
