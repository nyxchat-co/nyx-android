package com.nyx.nyxchat.ui.chat.components

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.nyx.nyxchat.ui.chat.GroupMemberUi
import com.nyx.nyxchat.ui.theme.MyApplicationTheme

private val previewMembers = listOf(
    GroupMemberUi(groupDid = "did:peer:self", name = "Bojana", isSelf = true),
    GroupMemberUi(groupDid = "did:peer:alice", name = "Mark Anderson", isSelf = false),
    GroupMemberUi(groupDid = "did:peer:bob", name = "Aleksandra Petrović-Nikolić", isSelf = false),
)

// The same group as its creator sees it: every member but us can be removed
private val previewMembersAsCreator = previewMembers.map { it.copy(canRemove = !it.isSelf) }

@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun GroupMembersSheetContentPreview() {
    MyApplicationTheme {
        GroupMembersSheetContent(
            members = previewMembers,
            onAddMembersClick = {},
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface),
        )
    }
}

@Preview(name = "Empty", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun GroupMembersSheetContentEmptyPreview() {
    MyApplicationTheme {
        GroupMembersSheetContent(
            members = emptyList(),
            onAddMembersClick = {},
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface),
        )
    }
}

@Preview(name = "Creator", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Creator RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Creator large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun GroupMembersSheetContentCreatorPreview() {
    MyApplicationTheme {
        GroupMembersSheetContent(
            members = previewMembersAsCreator,
            onAddMembersClick = {},
            onRemoveMemberClick = {},
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface),
        )
    }
}
