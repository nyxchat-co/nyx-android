package com.nyx.nyxchat.ui.groupmembers.components

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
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
private fun SelectableMemberRowPreview() {
    MyApplicationTheme {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
        ) {
            SelectableMemberRow(
                name = "Mark Anderson",
                seed = "chat-1",
                isSelected = true,
                onToggle = {},
            )
            SelectableMemberRow(
                name = "Aleksandra Petrović-Nikolić",
                seed = "chat-2",
                isSelected = false,
                onToggle = {},
            )
            SelectableMemberRow(
                name = "Jun Watanabe",
                seed = "chat-3",
                isSelected = true,
                onToggle = {},
                inviteFailed = true,
            )
            SelectableMemberRow(
                name = "Chiara Rossi",
                seed = "chat-4",
                isSelected = false,
                onToggle = {},
                alreadyInvited = true,
            )
            SelectableMemberRow(
                name = "Mateo García",
                seed = "chat-5",
                isSelected = false,
                onToggle = {},
                alreadyInGroup = true,
            )
            SelectableMemberRow(
                name = "Lena Fischer",
                seed = "chat-6",
                isSelected = false,
                onToggle = {},
                removedByCreator = true,
            )
        }
    }
}
