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
                isSelected = true,
                onToggle = {},
            )
            SelectableMemberRow(
                name = "Aleksandra Petrović-Nikolić",
                isSelected = false,
                onToggle = {},
            )
            SelectableMemberRow(
                name = "Jun Watanabe",
                isSelected = true,
                onToggle = {},
                inviteFailed = true,
            )
            SelectableMemberRow(
                name = "Chiara Rossi",
                isSelected = false,
                onToggle = {},
                alreadyInvited = true,
            )
            SelectableMemberRow(
                name = "Mateo García",
                isSelected = false,
                onToggle = {},
                alreadyInGroup = true,
            )
            SelectableMemberRow(
                name = "Lena Fischer",
                isSelected = false,
                onToggle = {},
                removedByCreator = true,
            )
        }
    }
}
