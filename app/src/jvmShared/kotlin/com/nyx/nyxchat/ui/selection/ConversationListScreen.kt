package com.nyx.nyxchat.ui.selection

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.ui.components.ChatItem
import com.nyx.nyxchat.ui.components.GlassBackdrop
import com.nyx.nyxchat.ui.components.GlassScene
import com.nyx.nyxchat.ui.components.ScrollbarOverlay
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.BackHandler
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked

/**
 * A full-screen list of conversations with the same selection as the chat list: the hidden chats
 * and the archive. Back leaves selection mode first, then calls [onBack].
 */
@Composable
fun ConversationListScreen(
    title: String,
    emptyText: String,
    conversations: List<Conversation>,
    isLoading: Boolean,
    selection: ConversationSelection,
    onBack: () -> Unit,
    onConversationClick: (String) -> Unit,
    onConversationLongClick: (Conversation) -> Unit,
    onSelectAll: () -> Unit,
    keyPrefix: String,
    modifier: Modifier = Modifier,
) {
    val selectionState by selection.state.collectAsStateWithLifecycle()
    val isSelecting = selectionState.isSelecting

    BackHandler(enabled = isSelecting, onBack = selection::exit)
    BackHandler(enabled = !isSelecting, onBack = onBack)

    GlassScene {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(NyxTheme.colors.background),
        ) {
            Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
                if (isSelecting) {
                    SelectionTopBar(
                        count = selectionState.count,
                        onExit = selection::exit,
                        onSelectAll = onSelectAll,
                    )
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Dimensions.spacingSmall, vertical = Dimensions.tabHeaderVerticalPaddingCompact),
                        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier.semantics { role = Role.Button },
                        ) {
                            NyxIcon(
                                glyph = NyxIcons.ChevronLeft,
                                contentDescription = stringResource(R.string.settings_content_desc_back),
                                modifier = Modifier.size(Dimensions.iconSizeMedium),
                                tint = NyxTheme.colors.content,
                            )
                        }
                        Text(
                            text = title,
                            modifier = Modifier.semantics { heading() },
                            fontSize = 24.sp,
                            color = NyxTheme.colors.content,
                            fontWeight = FontWeight.Normal,
                            letterSpacing = tracked((-1.2).sp),
                            fontFamily = BricolageGrotesque,
                        )
                    }
                }

                when {
                    isLoading -> Box(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = NyxTheme.colors.content.copy(alpha = 0.7f))
                    }
                    conversations.isEmpty() -> Box(
                        modifier = Modifier.weight(1f).fillMaxWidth().padding(Dimensions.emptyStatePadding),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        Text(
                            text = emptyText,
                            fontSize = 16.sp,
                            color = NyxTheme.colors.contentSecondary,
                            textAlign = TextAlign.Center,
                            fontFamily = Inter,
                        )
                    }
                    else -> GlassBackdrop(Modifier.weight(1f).fillMaxWidth()) {
                        val listState = rememberLazyListState()
                        ScrollbarOverlay(listState) {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                state = listState,
                                contentPadding = PaddingValues(
                                    top = Dimensions.tabListTopPadding,
                                    bottom = Dimensions.bottomBarContentSpacing,
                                ),
                            ) {
                                items(items = conversations, key = { "$keyPrefix${it.id}" }) { conversation ->
                                    ChatItem(
                                        conversation = conversation,
                                        onClick = onConversationClick,
                                        onLongClick = onConversationLongClick,
                                        isSelected = conversation.id in selectionState.selectedIds,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (isSelecting) {
                ConversationActionBar(
                    actions = selectionState.actions,
                    onAction = selection::onAction,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding(),
                )
            }
        }
    }

    ConversationSelectionDialogs(selection = selection, hazeState = null)
}
