package com.nyx.nyxchat.ui.groupmembers

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.nyx.nyxchat.ui.theme.MyApplicationTheme

private val previewCandidates = listOf(
    MemberCandidate(
        conversationId = "c1",
        pairwiseDid = "did:peer:alice",
        displayName = "Mark Anderson",
        ownName = "Mark Anderson",
        avatarUrl = null,
    ),
    MemberCandidate(
        conversationId = "c2",
        pairwiseDid = "did:peer:bob",
        displayName = "Aleksandra Petrović-Nikolić",
        ownName = "Aleksandra Petrović-Nikolić",
        avatarUrl = null,
    ),
    MemberCandidate(
        conversationId = "c3",
        pairwiseDid = "did:peer:carol",
        displayName = "Jun Watanabe",
        ownName = "Jun Watanabe",
        avatarUrl = null,
    ),
)

@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun GroupMembersContentPreview() {
    MyApplicationTheme {
        GroupMembersContent(
            state = GroupMembersUiState(
                groupId = "group-1",
                isLoading = false,
                candidates = previewCandidates,
                selectedDids = setOf("did:peer:alice"),
            ),
            onBackClick = {},
            onSearchQueryChange = {},
            onCandidateToggle = {},
            onInviteClick = {},
            onSkipClick = {},
            onRetryClick = {},
        )
    }
}

@Preview(name = "Partial failure", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun GroupMembersContentPartialFailurePreview() {
    MyApplicationTheme {
        GroupMembersContent(
            state = GroupMembersUiState(
                groupId = "group-1",
                isLoading = false,
                candidates = previewCandidates,
                selectedDids = setOf("did:peer:carol"),
                failedDids = setOf("did:peer:carol"),
            ),
            onBackClick = {},
            onSearchQueryChange = {},
            onCandidateToggle = {},
            onInviteClick = {},
            onSkipClick = {},
            onRetryClick = {},
        )
    }
}

@Preview(name = "Empty", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun GroupMembersContentEmptyPreview() {
    MyApplicationTheme {
        GroupMembersContent(
            state = GroupMembersUiState(groupId = "group-1", isLoading = false),
            onBackClick = {},
            onSearchQueryChange = {},
            onCandidateToggle = {},
            onInviteClick = {},
            onSkipClick = {},
            onRetryClick = {},
        )
    }
}
