package com.nyx.nyxchat.ui.whistles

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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.ui.NyxTestTags
import com.nyx.nyxchat.ui.chats.components.NewChatChooserSheet
import com.nyx.nyxchat.ui.components.ARCHIVED_ROW_KEY
import com.nyx.nyxchat.ui.components.ChatItem
import com.nyx.nyxchat.ui.components.GlassBackdrop
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.GlassScene
import com.nyx.nyxchat.ui.components.ListEntryRow
import com.nyx.nyxchat.ui.components.SearchEmptyState
import com.nyx.nyxchat.ui.components.SearchHeader
import com.nyx.nyxchat.ui.components.TabHeader
import com.nyx.nyxchat.ui.components.TabHeaderState
import com.nyx.nyxchat.ui.components.TabScaffold
import com.nyx.nyxchat.ui.components.glassBlur
import com.nyx.nyxchat.ui.components.offsetFromTop
import com.nyx.nyxchat.ui.components.rememberTabHeaderState
import com.nyx.nyxchat.ui.components.stayAtTop
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.selection.ConversationActionBar
import com.nyx.nyxchat.ui.selection.ConversationSelectionDialogs
import com.nyx.nyxchat.ui.selection.SelectionTopBar
import com.nyx.nyxchat.ui.selection.hasDialog
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.tracked
import com.nyx.nyxchat.ui.whistles.components.WhistleDefaults
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

@Composable
fun WhistlesScreen(
    navigationHandler: NavigationHandler? = null,
    viewModel: WhistlesViewModel = hiltViewModel(),
    modalHazeState: HazeState? = null,
    // Height of the translucent bottom bar this content draws behind, supplied by MainScreen
    bottomContentPadding: Dp = Dimensions.bottomNavHeight,
    onModalStateChanged: ((Boolean) -> Unit)? = null,
) {
    val uiState by viewModel.uiState.collectAsState()
    val selectionState by viewModel.selection.state.collectAsStateWithLifecycle()
    val selectedIds = selectionState.selectedIds
    val isSelecting = selectionState.isSelecting
    val effectiveModalHazeState = modalHazeState ?: remember { HazeState() }

    // MainScreen only registers the blur source while a modal is up, so every sheet this screen
    // can raise has to be counted here.
    val anyModalShowing = selectionState.hasDialog || uiState.showNewChatChooser
    LaunchedEffect(anyModalShowing) {
        onModalStateChanged?.invoke(anyModalShowing)
    }

    // Back leaves selection mode before it leaves the screen
    BackHandler(enabled = isSelecting, onBack = viewModel.selection::exit)

    GlassScene {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .then(
                    if (anyModalShowing) {
                        Modifier.hazeSource(effectiveModalHazeState)
                    } else {
                        Modifier
                    },
                ),
        ) {
            val listState = if (!uiState.isSearchActive && uiState.shouldShowWhistles) rememberLazyListState() else null
            // The search has a bar of its own, above what it finds
            val header = rememberTabHeaderState(collapses = !uiState.isSearchActive) { listState?.offsetFromTop() ?: 0 }
            TabScaffold(
                state = header,
                header = {
                    if (uiState.isSearchActive) {
                        if (isSelecting) {
                            SelectionTopBar(
                                count = selectionState.count,
                                onExit = viewModel.selection::exit,
                                onSelectAll = viewModel::onSelectAllClicked,
                            )
                        } else {
                            SearchHeader(
                                query = uiState.searchQuery,
                                onQueryChange = viewModel::onSearchQueryChanged,
                                onBack = viewModel::onSearchDeactivated,
                                placeholder = stringResource(R.string.search_whistles),
                            )
                        }
                    } else {
                        TabHeader(
                            title = stringResource(R.string.whistles_title),
                            state = header,
                            selection = if (isSelecting) {
                                {
                                    SelectionTopBar(
                                        count = selectionState.count,
                                        onExit = viewModel.selection::exit,
                                        onSelectAll = viewModel::onSelectAllClicked,
                                    )
                                }
                            } else {
                                null
                            },
                            actions = { SearchButton(viewModel::onSearchActivated) },
                        )
                    }
                },
            ) {
                when {
                    uiState.showSearchEmptyState -> {
                        SearchEmptyState(query = uiState.searchQuery)
                    }
                    uiState.shouldShowEmptyState -> {
                        EmptyStateSection(
                            onBrowseClick = viewModel::onNewWhistleSelected,
                            modifier = Modifier.padding(header.contentPadding()),
                        )
                    }
                    uiState.shouldShowWhistles || uiState.isSearchActive -> {
                        WhistlesListSection(
                            whistles = uiState.filteredWhistles,
                            isLoading = uiState.isLoadingWhistles,
                            onWhistleClick = viewModel::onWhistleClicked,
                            onWhistleLongClick = viewModel::onWhistleLongPressed,
                            selectedIds = selectedIds,
                            searchQuery = uiState.searchQuery,
                            listState = listState ?: rememberLazyListState(),
                            header = header,
                            bottomContentPadding = bottomContentPadding,
                            archivedCount = if (uiState.isSearchActive) 0 else uiState.archivedCount,
                            onArchivedClick = viewModel::onArchivedWhistlesRowClicked,
                        )
                    }
                    else -> {
                        if (uiState.isLoadingWhistles) {
                            Box(
                                modifier = Modifier
                                    .padding(header.contentPadding())
                                    .fillMaxSize(),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(
                                    color = MaterialTheme.colorScheme.onBackground.copy(
                                        alpha = WhistleDefaults.PROGRESS_ALPHA,
                                    ),
                                )
                            }
                        } else {
                            EmptyStateSection(
                                onBrowseClick = viewModel::onNewWhistleSelected,
                                modifier = Modifier.padding(header.contentPadding()),
                            )
                        }
                    }
                }
            }

            // The actions of the selection, above the translucent nav bar
            if (isSelecting) {
                ConversationActionBar(
                    actions = selectionState.actions,
                    onAction = viewModel.selection::onAction,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = bottomContentPadding),
                )
            }

            // FAB: the new-conversation chooser, the same sheet as on the Chats tab
            if (!isSelecting) {
                GlassButton(
                    text = "",
                    onClick = viewModel::onStartNewChat,
                    icon = NyxIcons.MessageCirclePlus,
                    iconSizeOverride = 32.dp,
                    contentDescription = stringResource(R.string.content_desc_new_conversation),
                    modifier = Modifier
                        .testTag(NyxTestTags.NEW_WHISTLE_FAB)
                        .align(Alignment.BottomEnd)
                        .padding(
                            end = Dimensions.contentPaddingHorizontal,
                            bottom = bottomContentPadding + Dimensions.bottomBarFabSpacing,
                        )
                        .then(
                            if (selectionState.hasDialog) {
                                Modifier.glassBlur(effectiveModalHazeState)
                            } else {
                                Modifier
                            },
                        ),
                    isRound = true,
                    size = ButtonSize.Large,
                )
            }
        }
    }

    // "New chat" / "New group" / "New whistle" / "Note to self" chooser - opened by the FAB
    if (uiState.showNewChatChooser) {
        NewChatChooserSheet(
            onDismiss = viewModel::onNewChatChooserDismissed,
            onNewChatClick = viewModel::onNewDirectChatSelected,
            onNewGroupClick = viewModel::onNewGroupSelected,
            onNewWhistleClick = viewModel::onNewWhistleSelected,
            onNoteToSelfClick = viewModel::onNewNoteToSelfSelected,
            hazeState = effectiveModalHazeState,
        )
    }

    // The PIN step-up, the one confirmation of a close or a delete, and the sheet for a new secret code
    ConversationSelectionDialogs(selection = viewModel.selection, hazeState = effectiveModalHazeState)
}

// Always there, as on Chats: the header looks the same with or without whistles
@Composable
private fun SearchButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        NyxIcon(
            glyph = NyxIcons.Search,
            contentDescription = stringResource(R.string.search_whistles),
            modifier = Modifier.size(Dimensions.iconSizeMedium),
            tint = MaterialTheme.colorScheme.onBackground,
        )
    }
}

@Composable
private fun WhistlesListSection(
    whistles: List<Conversation>,
    isLoading: Boolean,
    onWhistleClick: (String) -> Unit,
    onWhistleLongClick: (Conversation) -> Unit,
    selectedIds: Set<String>,
    listState: LazyListState,
    header: TabHeaderState,
    modifier: Modifier = Modifier,
    searchQuery: String = "",
    bottomContentPadding: Dp = Dimensions.bottomNavHeight,
    archivedCount: Int = 0,
    onArchivedClick: () -> Unit = {},
) {
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.TopCenter,
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier.padding(header.contentPadding()).padding(Dimensions.emptyStatePadding),
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = WhistleDefaults.PROGRESS_ALPHA),
            )
        } else {
            listState.stayAtTop(header)
            GlassBackdrop(Modifier.fillMaxSize()) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = header.contentPadding(
                        top = Dimensions.tabListTopPadding,
                        // Clears the translucent nav bar the list scrolls behind
                        bottom = bottomContentPadding + Dimensions.bottomBarContentSpacing,
                    ),
                ) {
                    items(
                        items = whistles,
                        key = { it.id },
                    ) { whistle ->
                        ChatItem(
                            conversation = whistle,
                            onClick = onWhistleClick,
                            onLongClick = onWhistleLongClick,
                            searchQuery = searchQuery,
                            isSelected = whistle.id in selectedIds,
                        )
                    }
                    if (archivedCount > 0) {
                        item(key = ARCHIVED_ROW_KEY) {
                            ListEntryRow(
                                icon = NyxIcons.Archive,
                                label = stringResource(R.string.archived_row_title, archivedCount),
                                onClick = onArchivedClick,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Nothing to show yet, plus the one thing there is to do about it.
 *
 * The call to action goes straight to the organisation directory, the "New whistle" row of the
 * FAB's chooser, because the round FAB is a glyph a first-time user has no reason to read as
 * "start here".
 */
@Composable
private fun EmptyStateSection(
    onBrowseClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Dimensions.emptyStateSpacing),
            modifier = Modifier.padding(Dimensions.emptyStatePadding),
        ) {
            NyxIcon(
                glyph = NyxIcons.MessagesOff,
                modifier = Modifier.size(40.dp),
                contentDescription = stringResource(R.string.content_desc_no_whistles),
                tint = MaterialTheme.colorScheme.onBackground,
            )

            Text(
                text = stringResource(R.string.whistles_empty_title),
                fontSize = 24.sp,
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.Normal,
                letterSpacing = tracked((-1.2).sp),
                textAlign = TextAlign.Center,
                fontFamily = BricolageGrotesque,
            )

            Text(
                text = stringResource(R.string.whistles_empty_subtitle),
                fontSize = 16.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
                fontWeight = FontWeight.Normal,
                textAlign = TextAlign.Center,
                fontFamily = Inter,
            )

            GlassButton(
                text = stringResource(R.string.whistles_directory_browse),
                onClick = onBrowseClick,
                icon = null,
                size = ButtonSize.Small,
            )
        }
    }
}
