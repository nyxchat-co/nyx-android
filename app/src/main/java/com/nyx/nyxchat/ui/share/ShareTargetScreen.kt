package com.nyx.nyxchat.ui.share

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.ChatItem
import com.nyx.nyxchat.ui.components.SearchBar
import com.nyx.nyxchat.ui.components.SearchEmptyState
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.selection.ConversationSelectionDialogs
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.tracked

/** Key of the note row; every other row's is prefixed, so a conversation id a peer chose never equals it. */
private const val NOTE_KEY = "note_to_self"
private const val CHAT_KEY_PREFIX = "chat_"

/** "Share to": the conversations a share can go into. Back drops the share. */
@Composable
fun ShareTargetScreen(viewModel: ShareTargetViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    BackHandler(onBack = viewModel::onCancel)
    val noteTitle = stringResource(R.string.note_to_self_title)
    LaunchedEffect(noteTitle) { viewModel.onNoteTitleChanged(noteTitle) }
    ShareTargetContent(
        state = state,
        onQueryChange = viewModel::onQueryChanged,
        onTargetClick = viewModel::onTargetClicked,
        onCancel = viewModel::onCancel,
    )
    ConversationSelectionDialogs(selection = viewModel.selection, hazeState = null)
}

@Composable
internal fun ShareTargetContent(
    state: ShareTargetUiState,
    onQueryChange: (String) -> Unit,
    onTargetClick: (String) -> Unit,
    onCancel: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        // The arrow of the bar is this screen's back; not focused, so the keyboard stays down until asked for
        SearchBar(
            query = state.query,
            onQueryChange = onQueryChange,
            onBack = onCancel,
            isActive = false,
        )
        Text(
            text = stringResource(R.string.share_target_title),
            modifier = Modifier.padding(horizontal = Dimensions.screenPaddingHorizontal, vertical = Dimensions.spacingSmall),
            fontSize = 24.sp,
            color = MaterialTheme.colorScheme.onBackground,
            fontFamily = BricolageGrotesque,
            letterSpacing = tracked((-1.2).sp),
        )

        when {
            state.isLoading -> CenteredLoading()
            state.targets.isEmpty && state.query.isNotBlank() -> SearchEmptyState(query = state.query)
            state.targets.isEmpty -> NoTargets()
            else -> LazyColumn(modifier = Modifier.fillMaxSize()) {
                state.targets.note?.let { note ->
                    item(key = NOTE_KEY) {
                        ChatItem(
                            conversation = note,
                            onClick = onTargetClick,
                        )
                    }
                }
                items(state.targets.chats, key = { "$CHAT_KEY_PREFIX${it.id}" }) { conversation ->
                    ChatItem(
                        conversation = conversation,
                        onClick = onTargetClick,
                        searchQuery = state.query,
                    )
                }
                if (state.targets.whistles.isNotEmpty()) {
                    item(key = "whistles-heading") {
                        Text(
                            text = stringResource(R.string.nav_whistles),
                            modifier = Modifier.padding(horizontal = Dimensions.screenPaddingHorizontal, vertical = Dimensions.spacingSmall),
                            fontSize = 14.sp,
                            fontFamily = Inter,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.75f),
                        )
                    }
                    items(state.targets.whistles, key = { "$CHAT_KEY_PREFIX${it.id}" }) { conversation ->
                        ChatItem(
                            conversation = conversation,
                            onClick = onTargetClick,
                            searchQuery = state.query,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CenteredLoading() {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator(color = MaterialTheme.colorScheme.onBackground)
    }
}

/** No conversation can take a share yet: a new install, or every conversation still pending. */
@Composable
private fun NoTargets() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(Dimensions.paddingXLarge),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
    ) {
        NyxIcon(
            glyph = NyxIcons.Share,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.5f),
            modifier = Modifier.size(Dimensions.iconSizeLarge),
        )
        Text(
            text = stringResource(R.string.share_target_empty_title),
            fontSize = 18.sp,
            color = MaterialTheme.colorScheme.onBackground,
            fontFamily = BricolageGrotesque,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.share_target_empty_subtitle),
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.75f),
            fontFamily = Inter,
            textAlign = TextAlign.Center,
        )
    }
}
