package com.nyx.nyxchat.ui.archive

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.selection.ConversationListScreen

/** The archive: the chats moved out of the main list, with the chat list's selection and "Unarchive" in place of archive. */
@Composable
fun ArchivedChatsScreen(
    modifier: Modifier = Modifier,
    viewModel: ArchivedChatsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    ConversationListScreen(
        title = stringResource(R.string.archived_screen_title),
        emptyText = stringResource(R.string.archived_empty_title),
        conversations = uiState.conversations,
        isLoading = uiState.isLoading,
        selection = viewModel.selection,
        onBack = viewModel::onBackClicked,
        onConversationClick = viewModel::onConversationClicked,
        onConversationLongClick = viewModel::onConversationLongPressed,
        onSelectAll = viewModel::onSelectAllClicked,
        keyPrefix = "archived_",
        modifier = modifier,
    )
}
