package com.nyx.nyxchat.ui.hidden

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.selection.ConversationListScreen

/**
 * The hidden chats: a list of the conversations the secret code reveals, with the same selection
 * as the chat list, "Unhide" in place of hide. It closes itself the moment the reveal ends.
 */
@Composable
fun HiddenChatsScreen(
    navigationHandler: NavigationHandler,
    modifier: Modifier = Modifier,
    viewModel: HiddenChatsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    // Back leaves selection mode first, then the list, which closes it for good
    ConversationListScreen(
        title = stringResource(R.string.hidden_chats_title),
        emptyText = stringResource(R.string.hidden_chats_empty),
        conversations = uiState.conversations,
        isLoading = uiState.isLoading,
        selection = viewModel.selection,
        onBack = viewModel::onBackClicked,
        onConversationClick = viewModel::onConversationClicked,
        onConversationLongClick = viewModel::onConversationLongPressed,
        onSelectAll = viewModel::onSelectAllClicked,
        keyPrefix = "hidden_",
        modifier = modifier,
    )
}
