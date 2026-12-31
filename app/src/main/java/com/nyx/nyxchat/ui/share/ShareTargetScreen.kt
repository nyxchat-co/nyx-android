package com.nyx.nyxchat.ui.share

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.chat.ForwardRules
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.ui.chat.ComposerKeyboard
import com.nyx.nyxchat.ui.components.BottomActionBar
import com.nyx.nyxchat.ui.components.ChatItem
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.components.NoPersonalizedLearning
import com.nyx.nyxchat.ui.components.SearchBar
import com.nyx.nyxchat.ui.components.SearchEmptyState
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.selection.ConversationSelectionDialogs
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.tracked

/** Key of the note row; every other row's is prefixed, so a conversation id a peer chose never equals it. */
private const val NOTE_KEY = "note_to_self"
private const val CHAT_KEY_PREFIX = "chat_"
private const val TEXT_MAX_LINES = 3

/** A row that takes no tap, dimmed as a member who cannot be picked. */
private const val UNAVAILABLE_ALPHA = 0.5f

/** "Share to": the conversations a share can go into. Back leaves a selection first, then drops the share. */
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
        onTargetSelect = viewModel::onTargetSelected,
        onTextChange = viewModel::onTextChanged,
        onSend = viewModel::onSend,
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
    onTargetSelect: (String) -> Unit = {},
    onTextChange: (String) -> Unit = {},
    onSend: () -> Unit = {},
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

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                state.isLoading -> CenteredLoading()
                state.targets.isEmpty && state.query.isNotBlank() -> SearchEmptyState(query = state.query)
                state.targets.isEmpty -> NoTargets()
                else -> LazyColumn(modifier = Modifier.fillMaxSize()) {
                    state.targets.note?.let { note ->
                        item(key = NOTE_KEY) {
                            TargetRow(note, state, onTargetClick, onTargetSelect)
                        }
                    }
                    items(state.targets.chats, key = { "$CHAT_KEY_PREFIX${it.id}" }) { conversation ->
                        TargetRow(conversation, state, onTargetClick, onTargetSelect)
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
                            TargetRow(conversation, state, onTargetClick, onTargetSelect)
                        }
                    }
                }
            }
        }

        if (state.isSelecting) SendToSelected(state, onTextChange, onSend)
    }
}

/**
 * A chat of the picker. A long press picks it, and so does the screen reader's "Select". A whistle thread takes a share
 * only alone: it is never picked, and while others are it takes no tap either.
 */
@Composable
private fun TargetRow(
    conversation: Conversation,
    state: ShareTargetUiState,
    onClick: (String) -> Unit,
    onSelect: (String) -> Unit,
) {
    val picks = conversation.type != ConversationType.WHISTLE
    val selected = state.isSelected(conversation)
    val unavailable = state.isSelecting && !picks
    val selectLabel = stringResource(R.string.share_target_select)
    ChatItem(
        conversation = conversation,
        onClick = if (unavailable) ({}) else onClick,
        modifier = when {
            unavailable -> Modifier.alpha(UNAVAILABLE_ALPHA).semantics { disabled() }
            picks && !selected -> Modifier.semantics {
                customActions = listOf(
                    CustomAccessibilityAction(selectLabel) {
                        // False past the limit: the screen reader says nothing was picked
                        val takes = state.selectedIds.size < ForwardRules.MAX_TARGETS
                        if (takes) onSelect(conversation.id)
                        takes
                    },
                )
            }
            else -> Modifier
        },
        onLongClick = if (picks) ({ onSelect(it.id) }) else null,
        searchQuery = state.query,
        isSelected = selected,
    )
}

/** The text that goes with the share and the button for the chats picked: it sends to several, and opens a lone one. */
@Composable
private fun SendToSelected(state: ShareTargetUiState, onTextChange: (String) -> Unit, onSend: () -> Unit) {
    val count = state.selectedIds.size
    BottomActionBar {
        NoPersonalizedLearning {
            GlassTextField(
                value = state.text,
                onValueChange = onTextChange,
                label = stringResource(R.string.forward_comment_hint),
                isError = state.errorRes != null,
                supportingText = state.errorRes?.let { stringResource(it) },
                keyboardOptions = ComposerKeyboard.keyboardOptions(asksIncognito = true),
                maxLines = TEXT_MAX_LINES,
            )
        }
        GlassButton(
            text = if (count == 1) stringResource(R.string.contact_exists_open_chat) else pluralStringResource(R.plurals.forward_send_to, count, count),
            onClick = onSend,
            enabled = !state.isSending,
            fillMaxWidth = true,
            size = ButtonSize.Large,
            fitOneLine = true,
        )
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
