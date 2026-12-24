package com.nyx.nyxchat.ui.calls

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.call.CallLogRow
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.call.callDurationText
import com.nyx.nyxchat.ui.call.callOutcomeGlyph
import com.nyx.nyxchat.ui.call.callOutcomeText
import com.nyx.nyxchat.ui.call.rememberCallStarter
import com.nyx.nyxchat.ui.chat.ChatCallEntry
import com.nyx.nyxchat.ui.chat.ChatCallViewModel
import com.nyx.nyxchat.ui.chat.isCallable
import com.nyx.nyxchat.ui.components.AvatarImage
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.ChatMenuItem
import com.nyx.nyxchat.ui.components.DeleteConfirmationModal
import com.nyx.nyxchat.ui.components.DeleteConfirmationType
import com.nyx.nyxchat.ui.components.GlowCheckmark
import com.nyx.nyxchat.ui.components.SELECTED_ROW_ALPHA
import com.nyx.nyxchat.ui.components.ScrollbarOverlay
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.platform.formatRelativeMinutes
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import com.nyx.nyxchat.ui.whistles.components.WhistleDefaults
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

@Composable
fun CallsScreen(
    navigationHandler: NavigationHandler? = null,
    viewModel: CallsViewModel = hiltViewModel(),
    callViewModel: ChatCallViewModel = hiltViewModel(),
    modalHazeState: HazeState? = null,
    // Height of the translucent bottom bar this content draws behind, supplied by MainScreen
    bottomContentPadding: Dp = Dimensions.bottomNavHeight,
    onModalStateChanged: ((Boolean) -> Unit)? = null,
    onSelectingChanged: ((Boolean) -> Unit)? = null,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val listed by callViewModel.listed.collectAsStateWithLifecycle()
    val tor by callViewModel.tor.collectAsStateWithLifecycle()
    val startCall = rememberCallStarter(callViewModel)
    var menuOpen by rememberSaveable { mutableStateOf(false) }
    val isSelecting = uiState.selection.isSelecting
    val modalShowing = menuOpen || uiState.dialog != null

    LaunchedEffect(modalShowing) { onModalStateChanged?.invoke(modalShowing) }
    DisposableEffect(isSelecting) {
        onSelectingChanged?.invoke(isSelecting)
        onDispose { onSelectingChanged?.invoke(false) }
    }
    BackHandler(enabled = isSelecting, onBack = viewModel::onExitSelection)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(NyxTheme.colors.background)
            .then(if (modalShowing && modalHazeState != null) Modifier.hazeSource(modalHazeState) else Modifier),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (isSelecting) {
                SelectionBar(
                    count = uiState.selection.ids.size,
                    onExit = viewModel::onExitSelection,
                    onDelete = viewModel::onDeleteSelectedClicked,
                )
            } else {
                HeaderSection(showMore = uiState.rows.isNotEmpty(), onMore = { menuOpen = true })
            }

            if (uiState.rows.isEmpty()) {
                if (uiState.isLoaded) EmptyContent(modifier = Modifier.weight(1f))
            } else {
                val listState = rememberLazyListState()
                ScrollbarOverlay(listState, Modifier.weight(1f)) {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(bottom = bottomContentPadding),
                    ) {
                        items(uiState.rows, key = { it.callId }) { row ->
                            val picked = row.callId in uiState.selection.ids
                            val entry = callViewModel.entry(row.canCall, listed, tor)
                            CallRow(
                                row = row,
                                selected = picked,
                                selecting = isSelecting,
                                callEntry = entry,
                                onClick = {
                                    if (isSelecting) {
                                        viewModel.onToggle(row.callId)
                                    } else {
                                        navigationHandler?.navigate(Destinations.callInfoRoute(row.conversationId)) { launchSingleTop = true }
                                    }
                                },
                                onSelect = { viewModel.onToggle(row.callId) },
                                onCallBack = { startCall(row.conversationId, row.media, entry) },
                            )
                        }
                    }
                }
            }
        }
    }

    if (menuOpen) {
        BottomSheetModal(title = "", onDismiss = { menuOpen = false }, hazeState = modalHazeState) {
            ChatMenuItem(
                label = stringResource(R.string.calls_clear_log),
                icon = NyxIcons.Trash,
                onClick = {
                    menuOpen = false
                    viewModel.onClearLogClicked()
                },
            )
        }
    }

    val count = uiState.selection.ids.size
    DeleteConfirmationModal(
        isVisible = uiState.dialog != null,
        itemType = DeleteConfirmationType.CHAT,
        onDeleteConfirmed = { viewModel.onDialogConfirmed() },
        onDismiss = viewModel::onDialogDismissed,
        hazeState = modalHazeState,
        title = if (uiState.dialog == CallsDialog.CLEAR_LOG) stringResource(R.string.calls_clear_log_confirm_title) else null,
        message = if (uiState.dialog == CallsDialog.CLEAR_LOG) {
            stringResource(R.string.calls_clear_log_confirm_body)
        } else {
            pluralStringResource(R.plurals.calls_delete_selected_confirm, count, count)
        },
    )
}

@Composable
private fun CallRow(
    row: CallLogRow,
    selected: Boolean,
    selecting: Boolean,
    callEntry: ChatCallEntry,
    onClick: () -> Unit,
    onSelect: () -> Unit,
    onCallBack: () -> Unit,
) {
    val title = row.name ?: stringResource(R.string.chat_unknown_user)
    val selectLabel = stringResource(R.string.calls_select_action)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (selected) NyxTheme.colors.content.copy(alpha = SELECTED_ROW_ALPHA) else Color.Transparent)
            .semantics {
                this.selected = selected
                customActions = listOf(
                    CustomAccessibilityAction(selectLabel) {
                        onSelect()
                        true
                    },
                )
            }
            .combinedClickable(onClick = onClick, onLongClick = onSelect)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AvatarImage(
            name = title,
            seed = row.conversationId,
            imageUrl = null,
            avatar = row.avatar,
            size = Dimensions.avatarSizeChatHeader,
            cornerRadius = Dimensions.avatarCornerRadiusChatHeader,
            contentDescription = null,
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                fontFamily = BricolageGrotesque,
                fontSize = 16.sp,
                letterSpacing = tracked((-0.8).sp),
                color = NyxTheme.colors.content,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                NyxIcon(
                    glyph = callOutcomeGlyph(row.direction, row.outcome),
                    contentDescription = null,
                    tint = NyxTheme.colors.contentSecondary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = summary(row),
                    fontFamily = Inter,
                    fontSize = 12.sp,
                    color = NyxTheme.colors.contentSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (row.media == CallMedia.VIDEO) {
                    NyxIcon(
                        glyph = NyxIcons.Video,
                        contentDescription = null,
                        tint = NyxTheme.colors.contentSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        when {
            selected -> GlowCheckmark()
            !selecting && callEntry != ChatCallEntry.Hidden -> {
                val video = row.media == CallMedia.VIDEO
                IconButton(
                    onClick = onCallBack,
                    modifier = Modifier.size(Dimensions.minTouchTarget),
                ) {
                    NyxIcon(
                        glyph = if (video) NyxIcons.Video else NyxIcons.Phone,
                        contentDescription = stringResource(if (video) R.string.call_video_call else R.string.call_voice_call),
                        tint = NyxTheme.colors.contentSecondary.copy(alpha = if (callEntry.isCallable()) 1f else DISABLED_ALPHA),
                        modifier = Modifier.size(Dimensions.iconSizeMedium),
                    )
                }
            }
        }
    }
}

private const val DISABLED_ALPHA = 0.4f

@Composable
private fun summary(row: CallLogRow): String {
    val whenText = formatRelativeMinutes(row.startedAtMs, System.currentTimeMillis())
    return listOfNotNull(callOutcomeText(row.direction, row.outcome), callDurationText(row.durationMs), whenText).joinToString(", ")
}

@Composable
internal fun HeaderSection(showMore: Boolean, onMore: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 20.dp)
            // As tall as the Whistles header, whose search button is a minimum-size touch target
            .minimumInteractiveComponentSize(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.calls_title),
            fontSize = 36.sp,
            color = NyxTheme.colors.content,
            fontWeight = FontWeight.Normal,
            letterSpacing = tracked((-1.8).sp),
            fontFamily = BricolageGrotesque,
        )
        if (showMore) MoreButton(onMore)
    }
}

@Composable
private fun SelectionBar(count: Int, onExit: () -> Unit, onDelete: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.contentPaddingHorizontal, vertical = Dimensions.tabHeaderVerticalPaddingCompact),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onExit) {
                NyxIcon(
                    glyph = NyxIcons.X,
                    contentDescription = stringResource(R.string.selection_exit),
                    modifier = Modifier.size(Dimensions.iconSizeMedium),
                    tint = NyxTheme.colors.content,
                )
            }
            Text(
                text = pluralStringResource(R.plurals.calls_selected_count, count, count),
                fontSize = 20.sp,
                color = NyxTheme.colors.content,
                fontWeight = FontWeight.Normal,
                letterSpacing = tracked((-1).sp),
                fontFamily = BricolageGrotesque,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onDelete) {
                NyxIcon(
                    glyph = NyxIcons.Trash,
                    contentDescription = stringResource(R.string.chat_menu_action_delete),
                    modifier = Modifier.size(Dimensions.iconSizeMedium),
                    tint = NyxTheme.colors.content,
                )
            }
        }
    }
}

@Composable
private fun MoreButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        NyxIcon(
            glyph = NyxIcons.DotsVertical,
            contentDescription = stringResource(R.string.chat_more_options),
            modifier = Modifier.size(Dimensions.iconSizeMedium),
            tint = NyxTheme.colors.content,
        )
    }
}

@Composable
private fun EmptyContent(modifier: Modifier = Modifier) {
    // The same block, anchored the same way, as the empty Whistles tab
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Dimensions.emptyStateSpacing),
            modifier = Modifier.padding(Dimensions.emptyStatePadding),
        ) {
            NyxIcon(
                glyph = NyxIcons.PhoneOff,
                contentDescription = null,
                modifier = Modifier.size(40.dp),
                tint = NyxTheme.colors.content,
            )
            Text(
                text = stringResource(R.string.call_empty_title),
                fontSize = 24.sp,
                color = NyxTheme.colors.content,
                fontWeight = FontWeight.Normal,
                letterSpacing = tracked((-1.2).sp),
                textAlign = TextAlign.Center,
                fontFamily = BricolageGrotesque,
            )
            Text(
                text = stringResource(R.string.call_empty_subtitle),
                fontSize = 16.sp,
                color = NyxTheme.colors.content.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
                fontWeight = FontWeight.Normal,
                textAlign = TextAlign.Center,
                fontFamily = Inter,
            )
        }
    }
}
