package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.archive.ArchivedChatsViewModel
import com.nyx.nyxchat.ui.components.CenteredProgress
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.BackHandler
import com.nyx.nyxchat.ui.platform.LocalVisibleChats
import com.nyx.nyxchat.ui.platform.OpenableChat
import com.nyx.nyxchat.ui.selection.ConversationActionBar
import com.nyx.nyxchat.ui.selection.ConversationSelectionDialogs
import com.nyx.nyxchat.ui.selection.SelectionTopBar
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked

/**
 * The archive, in the list column of the main window: the chat that is open stays beside it.
 *
 * @param openChatId the chat on the right, whose row is marked
 * @param closesOnEscape whether nothing is open beside it, so Escape is the archive's
 */
@Composable
fun ArchivedListPane(
    openChatId: String?,
    viewModel: ArchivedChatsViewModel,
    closesOnEscape: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val selection by viewModel.selection.state.collectAsStateWithLifecycle()
    val menu = LocalWindowMenu.current
    val openMenu = rememberRowMenu(viewModel.selection, viewModel::onConversationLongPressed)
    val picks = rememberRowPicks()
    val close = {
        viewModel.selection.exit()
        onBack()
    }

    BackHandler(enabled = closesOnEscape, onBack = close)
    BackHandler(enabled = selection.isSelecting, onBack = viewModel.selection::exit)
    LocalVisibleChats.current?.let { visibleChats ->
        LaunchedEffect(visibleChats, state.conversations) {
            visibleChats.show(state.conversations.map { OpenableChat(it.id) { viewModel.onConversationClicked(it.id) } })
        }
    }

    Column(modifier.fillMaxSize()) {
        if (selection.isSelecting) {
            SelectionTopBar(count = selection.count, onExit = viewModel.selection::exit, onSelectAll = viewModel::onSelectAllClicked)
        } else {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 10.dp, top = 10.dp, end = 10.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WindowIconButton(icon = NyxIcons.ChevronLeft, label = stringResource(R.string.settings_content_desc_back), onClick = close)
                Text(
                    text = stringResource(R.string.archived_screen_title),
                    fontFamily = BricolageGrotesque,
                    fontWeight = FontWeight.Normal,
                    fontSize = 26.sp,
                    lineHeight = 44.sp,
                    letterSpacing = tracked((-1.3).sp),
                    color = NyxTheme.colors.content,
                    modifier = Modifier.semantics { heading() },
                )
            }
        }
        Box(Modifier.weight(1f)) {
            when {
                state.isLoading -> CenteredProgress(color = NyxTheme.colors.content)
                state.conversations.isEmpty() -> Said(stringResource(R.string.archived_empty_title))
                else -> RowList {
                    items(state.conversations, key = { "archived_${it.id}" }) { chat ->
                        ChatListRow(
                            conversation = chat,
                            isOpen = chat.id == openChatId,
                            isSelected = chat.id in selection.selectedIds,
                            onClick = {
                                if (picks()) viewModel.onConversationLongPressed(chat) else viewModel.onConversationClicked(chat.id)
                            },
                            onMenu = { anchor, at -> openMenu(chat, anchor, at) },
                        )
                    }
                }
            }
        }
        if (selection.isSelecting) ConversationActionBar(actions = selection.actions, onAction = viewModel.selection::onAction)
    }

    ConversationSelectionDialogs(selection = viewModel.selection, hazeState = menu.haze)
}
