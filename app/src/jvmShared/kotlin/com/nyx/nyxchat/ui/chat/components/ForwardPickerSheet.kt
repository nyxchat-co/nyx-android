package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.ui.chat.ComposerKeyboard
import com.nyx.nyxchat.ui.chat.selection.ForwardPickerState
import com.nyx.nyxchat.ui.chat.selection.ForwardPickerViewModel
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.ChatSearchField
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.FloatingSheetActions
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.components.LocalModalLook
import com.nyx.nyxchat.ui.components.NoPersonalizedLearning
import com.nyx.nyxchat.ui.components.NoteToSelfAvatar
import com.nyx.nyxchat.ui.components.SearchBar
import com.nyx.nyxchat.ui.components.WindowActions
import com.nyx.nyxchat.ui.groupmembers.components.SelectableMemberRow
import com.nyx.nyxchat.ui.groupmembers.components.WindowPickAvatarCorner
import com.nyx.nyxchat.ui.groupmembers.components.WindowPickAvatarSize
import com.nyx.nyxchat.ui.selection.ConversationSelectionDialogs
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import dev.chrisbanes.haze.HazeState

/**
 * The picker a forward asks for: a search over the chats, the recent ones first, a check on
 * each chat picked, an optional comment, and a button that sends to as many chats as are picked.
 * Chats that take no forward (a whistle thread, a closed or pending chat) are not listed.
 *
 * A forward is sent as new messages of ours, so the picker says nothing about where they came from;
 * [onForwarded] is called, with the number of chats, once the forward is set going, and the sending
 * itself carries on after the sheet is gone.
 *
 * @param sourceConversationId the chat the [messageIds] are in
 */
@Composable
internal fun ForwardPickerSheet(
    sourceConversationId: String,
    messageIds: List<String>,
    onDismiss: () -> Unit,
    onForwarded: (Int) -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    viewModel: ForwardPickerViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.reset() }
    val noteTitle = stringResource(R.string.note_to_self_title)
    LaunchedEffect(noteTitle) { viewModel.onNoteTitleChange(noteTitle) }

    BottomSheetModal(
        title = stringResource(R.string.forward_title),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
        scrollable = false,
    ) {
        ForwardPickerContent(
            state = state,
            onQueryChange = viewModel::onQueryChange,
            onCommentChange = viewModel::onCommentChange,
            onToggle = viewModel::toggle,
            onSend = { viewModel.send(sourceConversationId, messageIds, onForwarded) },
            onCancel = onDismiss,
        )
    }
    // The secret code a hidden note to self asks for
    ConversationSelectionDialogs(selection = viewModel.selection, hazeState = hazeState)
}

/**
 * The search, the chats, the comment and the send button, without the sheet chrome or the view model.
 * [onCancel] is the quiet button a window's panel has beside Forward.
 */
@Composable
internal fun ColumnScope.ForwardPickerContent(
    state: ForwardPickerState,
    onQueryChange: (String) -> Unit,
    onCommentChange: (String) -> Unit,
    onToggle: (String) -> Unit,
    onSend: () -> Unit,
    onCancel: () -> Unit,
) {
    val isWindow = LocalModalLook.current.isWindow
    val inset = if (isWindow) WINDOW_INSET else INSET
    val sections = state.sections
    val noteTitle = stringResource(R.string.note_to_self_title)

    // What is searched for is as private as what is written, and either field keeps it out of the keyboard's learning
    if (isWindow) {
        ChatSearchField(state.query, onQueryChange, Modifier.padding(horizontal = inset), label = stringResource(R.string.forward_search_hint))
    } else {
        SearchBar(
            query = state.query,
            onQueryChange = onQueryChange,
            onBack = null,
            placeholder = stringResource(R.string.forward_search_hint),
            isActive = false,
            horizontalPadding = inset,
        )
    }

    val count = state.selectedIds.size
    val list = @Composable { commentModifier: Modifier ->
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Dimensions.paragraphGap)) {
            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = LIST_MAX_HEIGHT)) {
                sections.note?.let { note ->
                    item(key = "note_to_self") { PickerRow(note, noteTitle, note.id in state.selectedIds, inset) { onToggle(note.id) } }
                }
                // A window's panel is one list, in the same order
                if (sections.recent.isNotEmpty()) {
                    if (!isWindow) item(key = "header_recent") { SectionLabel(stringResource(R.string.forward_recent), inset) }
                    items(sections.recent, key = { "recent_${it.id}" }) { chat ->
                        PickerRow(chat, noteTitle, chat.id in state.selectedIds, inset) { onToggle(chat.id) }
                    }
                }
                if (sections.others.isNotEmpty()) {
                    if (!sections.searching && !isWindow) item(key = "header_all") { SectionLabel(stringResource(R.string.forward_all_chats), inset) }
                    items(sections.others, key = { "all_${it.id}" }) { chat ->
                        PickerRow(chat, noteTitle, chat.id in state.selectedIds, inset) { onToggle(chat.id) }
                    }
                }
                if (sections.note == null && sections.recent.isEmpty() && sections.others.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            text = stringResource(R.string.forward_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = NyxTheme.colors.contentSecondary,
                            modifier = Modifier.padding(horizontal = inset, vertical = Dimensions.paragraphGap),
                        )
                    }
                }
            }

            NoPersonalizedLearning {
                GlassTextField(
                    modifier = commentModifier,
                    value = state.comment,
                    onValueChange = onCommentChange,
                    label = stringResource(R.string.forward_comment_hint),
                    keyboardOptions = ComposerKeyboard.keyboardOptions(asksIncognito = true),
                    maxLines = COMMENT_MAX_LINES,
                )
            }

            state.errorRes?.let { error ->
                Text(
                    text = stringResource(error),
                    style = MaterialTheme.typography.bodySmall,
                    color = NyxTheme.colors.errorText,
                    modifier = Modifier.padding(horizontal = inset),
                )
            }
        }
    }

    if (isWindow) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) { list(Modifier.padding(horizontal = inset)) }
        WindowActions(Modifier.padding(start = inset, top = 20.dp, end = inset)) {
            FlatButton(text = stringResource(R.string.button_cancel), onClick = onCancel, size = ButtonSize.Window)
            GlassButton(
                text = stringResource(R.string.message_action_forward),
                onClick = onSend,
                enabled = state.canSend,
                size = ButtonSize.Window,
                icon = null,
            )
        }
    } else {
        // Send floats at the sheet's bottom; the capped list, the comment and the error scroll under it
        FloatingSheetActions(
            modifier = Modifier.weight(1f, fill = false),
            horizontalPadding = inset,
            buttons = {
                GlassButton(
                    text = if (count == 0) stringResource(R.string.message_action_forward) else pluralStringResource(R.plurals.forward_send_to, count, count),
                    onClick = onSend,
                    enabled = state.canSend,
                    fillMaxWidth = true,
                    size = ButtonSize.Medium,
                    fitOneLine = true,
                )
            },
        ) { list(Modifier.padding(horizontal = inset).liftedOverButton()) }
    }
}

/** One chat of the picker, as a row of the group member picker. */
@Composable
private fun PickerRow(chat: Conversation, noteTitle: String, selected: Boolean, inset: Dp, onToggle: () -> Unit) {
    val name = if (chat.isNoteToSelf) noteTitle else chat.displayName
    val inWindow = LocalModalLook.current.isWindow
    SelectableMemberRow(
        name = name,
        seed = chat.id,
        isSelected = selected,
        onToggle = onToggle,
        // The row brings its own inset, which is wider than a window's
        modifier = Modifier.padding(horizontal = (inset - Dimensions.contentPaddingHorizontal).coerceAtLeast(0.dp)),
        avatarUrl = chat.avatarUrl,
        avatar = chat.avatarRef,
        leading = if (chat.isNoteToSelf) {
            {
                NoteToSelfAvatar(
                    size = if (inWindow) WindowPickAvatarSize else Dimensions.avatarSizeListItem,
                    cornerRadius = if (inWindow) WindowPickAvatarCorner else Dimensions.avatarCornerRadiusListItem,
                )
            }
        } else {
            null
        },
    )
}

@Composable
private fun SectionLabel(text: String, inset: Dp) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = NyxTheme.colors.contentSecondary,
        modifier = Modifier
            .padding(start = inset, top = Dimensions.paragraphGap, bottom = Dimensions.textGapTight)
            .semantics { heading() },
    )
}

private val INSET = 24.dp
private val WINDOW_INSET = 8.dp
private const val COMMENT_MAX_LINES = 3
private val LIST_MAX_HEIGHT = 320.dp
