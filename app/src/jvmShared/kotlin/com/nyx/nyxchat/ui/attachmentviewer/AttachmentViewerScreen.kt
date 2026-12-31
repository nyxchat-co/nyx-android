package com.nyx.nyxchat.ui.attachmentviewer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.ui.chat.AttachmentAction
import com.nyx.nyxchat.ui.chat.AttachmentExportHost
import com.nyx.nyxchat.ui.chat.AttachmentStatus
import com.nyx.nyxchat.ui.chat.AttachmentUi
import com.nyx.nyxchat.ui.chat.PlaybackUi
import com.nyx.nyxchat.ui.chat.canSeekVideo
import com.nyx.nyxchat.ui.chat.components.AttachmentBubbleDefaults
import com.nyx.nyxchat.ui.chat.components.AttachmentImage
import com.nyx.nyxchat.ui.chat.components.AttachmentPicture
import com.nyx.nyxchat.ui.chat.components.DeleteMessagesSheet
import com.nyx.nyxchat.ui.chat.components.ForwardPickerSheet
import com.nyx.nyxchat.ui.chat.components.ReactionPickerBar
import com.nyx.nyxchat.ui.chat.components.ReactionPickerSheet
import com.nyx.nyxchat.ui.chat.components.formatMessageTime
import com.nyx.nyxchat.ui.chat.components.imageFailure
import com.nyx.nyxchat.ui.chat.components.statusText
import com.nyx.nyxchat.ui.chat.formatPlaybackTime
import com.nyx.nyxchat.ui.chat.reactionStripsOf
import com.nyx.nyxchat.ui.chat.reactions.MessageReactionsViewModel
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.ChatMenuItem
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.inapp.TransientNotices
import com.nyx.nyxchat.ui.platform.BackHandler
import com.nyx.nyxchat.ui.platform.formatFileSize
import com.nyx.nyxchat.ui.platform.formatShortDateTime
import com.nyx.nyxchat.ui.platform.formatShortDateWithYear
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.whistles.components.WhistleDefaults
import com.nyx.nyxchat.utils.rememberPlatformContext
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/**
 * One image or video of a chat, full screen (`docs/protocols/attachments.md`, "On the device"): a zoomable image, or a
 * video on a secure surface with play, pause and progress. A received item that is here has the
 * export menu in the top bar: "Share…" and "Save to device", as far as it offers them.
 *
 * The screen lives inside `MainActivity`, which sets `FLAG_SECURE`; the video's `SurfaceView` is
 * its own surface and is made secure on its own.
 */
@Composable
fun AttachmentViewerScreen(viewModel: AttachmentViewerViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    val look = LocalViewerLook.current
    // A window says in a notice of its own why a view-once item stays closed
    val notices = remember(look == null) { viewModel.transientMessages.filter { look == null || it != R.string.attachment_viewer_view_once_capture } }
    TransientNotices(notices)
    val reactionsViewModel: MessageReactionsViewModel = hiltViewModel()
    TransientNotices(reactionsViewModel.notices)
    val reactions by reactionsViewModel.reactions.collectAsStateWithLifecycle()
    val barSlots by reactionsViewModel.barSlots.collectAsStateWithLifecycle()
    val recentReactions by reactionsViewModel.recent.collectAsStateWithLifecycle()
    var moreReactions by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val reactable = state.message?.takeIf { it.canReact }
    LaunchedEffect(reactable == null) { if (reactable == null) moreReactions = false }
    val held = remember(reactions, reactable?.id, reactable?.ownDid) {
        reactable?.let { reactionStripsOf(reactions, it.ownDid)[it.id]?.ownEmoji }
    }

    ViewOnceGuard(viewOnce = state.viewOnce, onStopped = viewModel::onStopped)
    BackHandler(onBack = viewModel::navigateBack)

    // The viewer is the blur source behind the export menu and its confirmation, registered only
    // while one of them shows. A video's own surface is not part of the Compose content, so it
    // does not blur.
    val exportHazeState = remember { HazeState() }
    val exportUi by viewModel.attachmentExport.state.collectAsStateWithLifecycle()
    val isExportModalVisible = exportUi.menu != null || exportUi.confirmation != null || state.sheet != null || moreReactions

    AttachmentViewerContent(
        state = state,
        onBackClick = viewModel::navigateBack,
        onTogglePlayback = viewModel::onTogglePlayback,
        onSeek = viewModel::onSeek,
        onSeekBy = viewModel::onSeekBy,
        onToggleMute = viewModel::onToggleMute,
        onDownloadClick = viewModel::onDownload,
        onMenuClick = viewModel::onMenuClick,
        reactions = reactable?.let { target ->
            {
                ReactionPickerBar(
                    slots = barSlots,
                    held = held,
                    onPick = { emoji ->
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        reactionsViewModel.react(target.id, emoji)
                    },
                    onMore = { moreReactions = true },
                )
            }
        },
        onPageSelected = viewModel::onPageSelected,
        modifier = if (isExportModalVisible) Modifier.hazeSource(exportHazeState) else Modifier,
        actions = viewerActions(viewModel),
        onMenuDismiss = viewModel::onSheetDismissed,
    )

    if (state.refusedHere) look?.refused?.invoke(viewModel::navigateBack)

    ViewerSheets(state = state, viewModel = viewModel, hazeState = exportHazeState)

    if (moreReactions && reactable != null) {
        ReactionPickerSheet(
            recent = recentReactions,
            onPick = { emoji ->
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                reactionsViewModel.react(reactable.id, emoji)
                moreReactions = false
            },
            onDismiss = { moreReactions = false },
            hazeState = exportHazeState,
        )
    }

    AttachmentExportHost(export = viewModel.attachmentExport, hazeState = exportHazeState)
}

/** What the top bar's menu does; each row is offered only where the message allows it. */
internal class ViewerActions(
    val onReply: () -> Unit = {},
    val onForward: () -> Unit = {},
    val onShare: (String) -> Unit = {},
    val onSave: (String) -> Unit = {},
    val onOpenWith: (String) -> Unit = {},
    /** Null where the viewer opened from the chat itself: the row is not offered. */
    val onShowInChat: (() -> Unit)? = null,
    val onAllMedia: () -> Unit = {},
    val onInfo: () -> Unit = {},
    val onDelete: () -> Unit = {},
)

@Composable
internal fun AttachmentViewerContent(
    state: AttachmentViewerUiState,
    onBackClick: () -> Unit,
    onTogglePlayback: () -> Unit,
    onDownloadClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    onSeek: (Float) -> Unit = {},
    onSeekBy: (Long) -> Unit = {},
    onToggleMute: () -> Unit = {},
    onMenuClick: () -> Unit = {},
    reactions: (@Composable () -> Unit)? = null,
    onPageSelected: (Int) -> Unit = {},
    actions: ViewerActions = ViewerActions(),
    onMenuDismiss: () -> Unit = {},
) {
    val look = LocalViewerLook.current
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(initialPage = state.index) { state.items.size }
    val keys = remember { FocusRequester() }
    val toPage: (Int) -> Unit = { page ->
        // The arrow to the first or last page goes away with the focus, and without a focus no key arrives
        if (canSeekVideo && (page == 0 || page == state.items.lastIndex)) keys.requestFocus()
        scope.launch { pagerState.animateScrollToPage(page) }
    }
    var chromeVisible by rememberSaveable { mutableStateOf(true) }
    // The page nearest the screen's middle, which leads the settled one while a swipe runs: the
    // title names what the user sees
    val shown = state.items.getOrNull(pagerState.currentPage) ?: state.item
    val message = state.message
    val senderTitle = message?.let { if (it.own) stringResource(R.string.chat_reply_to_you) else it.sender }
    if (canSeekVideo) LaunchedEffect(Unit) { keys.requestFocus() }
    // The system bar insets are the app scaffold's, as on every other screen
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .swipeDownToClose(onBackClick)
            .then(
                if (canSeekVideo) {
                    Modifier
                        .focusRequester(keys)
                        .focusable()
                        .onPreviewKeyEvent { event -> state.item?.kind == AttachmentKind.VIDEO && event.type == KeyEventType.KeyDown && videoKey(event.key, onTogglePlayback, onSeekBy, onToggleMute) }
                } else {
                    Modifier
                },
            ),
    ) {
        AnimatedVisibility(visible = chromeVisible, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            val moment = message?.let { formatMoment(it.sentAt) }
            val paged = state.items.size > 1
            // "2 / 6": where the swipe stands in the message's pictures
            val counter = stringResource(R.string.attachment_viewer_counter, pagerState.currentPage + 1, state.items.size).takeIf { paged }
            val counterDescription = shown?.takeIf { paged }?.let { item ->
                stringResource(
                    if (item.kind == AttachmentKind.VIDEO) R.string.attachment_album_cell_video else R.string.attachment_album_cell_photo,
                    pagerState.currentPage + 1,
                    state.items.size,
                )
            }
            val title = when {
                state.viewOnce -> stringResource(R.string.attachment_viewer_view_once)
                senderTitle != null -> senderTitle
                else -> shown?.let { viewerTitle(it) }.orEmpty()
            }
            val subtitle = if (state.viewOnce) null else listOfNotNull(moment, counter).joinToString(" · ").ifEmpty { null }
            // A screen reader would read "2 / 6" as "2 slash 6", so it hears the cell's own label
            val subtitleDescription = if (state.viewOnce) null else listOfNotNull(moment, counterDescription).joinToString(" · ").ifEmpty { null }
            val onMore = onMenuClick.takeIf { message != null && !state.viewOnce }
            if (look == null) {
                ViewerHeader(title, subtitle, subtitleDescription, onBackClick, onMoreClick = onMore)
            } else {
                val exportable = shown?.takeIf { !state.viewOnce && AttachmentAction.EXPORT in it.actions }
                look.header(
                    ViewerHeaderUi(
                        title = title,
                        subtitle = subtitle,
                        subtitleDescription = subtitleDescription,
                        onClose = onBackClick,
                        onSave = exportable?.let { item -> { actions.onSave(item.id) } },
                        onForward = actions.onForward.takeIf { message?.canForward == true && !state.viewOnce },
                        onMore = onMore,
                        menu = message?.takeIf { state.sheet == ViewerSheet.MENU }?.let { ViewerMenuUi(it, actions, onMenuDismiss) },
                    ),
                )
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            val item = state.item
            when {
                state.isLoading -> CircularProgressIndicator(
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = WhistleDefaults.PROGRESS_ALPHA),
                )
                item == null -> if (look == null || !state.refusedHere) StatusMessage(text = stringResource(R.string.attachment_state_unopenable))
                else -> ViewerPager(
                    state = state,
                    pagerState = pagerState,
                    onPageSelected = onPageSelected,
                    onTogglePlayback = onTogglePlayback,
                    onSeek = onSeek,
                    onDownloadClick = onDownloadClick,
                    onTap = { chromeVisible = !chromeVisible },
                    onToggleMute = onToggleMute,
                    modifier = Modifier.padding(horizontal = look?.sides ?: 0.dp),
                )
            }
            if (look != null && state.items.size > 1) look.arrows.invoke(this, pagerState.currentPage, state.items.size, toPage)
        }

        if (message != null && !state.viewOnce) {
            AnimatedVisibility(visible = chromeVisible, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                Column {
                    message.caption?.let { caption ->
                        Text(
                            text = caption,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                            textAlign = TextAlign.Center.takeIf { look != null },
                            maxLines = CAPTION_MAX_LINES,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Dimensions.contentPaddingHorizontal, vertical = Dimensions.spacingSmall),
                        )
                    }
                    if (look == null) {
                        reactions?.invoke()
                    } else {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Box(Modifier.widthIn(max = look.barWidth)) { reactions?.invoke() } }
                    }
                }
            }
        }

        if (look != null && chromeVisible && state.items.size > 1) look.strip(state.items, pagerState.currentPage, toPage)
    }
}

/** A pull down on the picture at rest closes the viewer; a zoomed picture takes the drag for itself. */
private fun Modifier.swipeDownToClose(onClose: () -> Unit): Modifier = pointerInput(onClose) {
    var pulled = 0f
    val threshold = CLOSE_DRAG.dp.toPx()
    detectVerticalDragGestures(
        onDragStart = { pulled = 0f },
        onDragEnd = { if (pulled > threshold) onClose() },
        onDragCancel = { pulled = 0f },
        onVerticalDrag = { _, delta -> pulled += delta },
    )
}

@Composable
private fun formatMoment(millis: Long): String {
    val context = rememberPlatformContext()
    // A window shows the time of day as its chat does
    return if (LocalViewerLook.current == null) formatShortDateTime(context, millis) else "${formatShortDateWithYear(context, millis)}, ${formatMessageTime(millis)}"
}

private val OPEN_WITH_KINDS = setOf(AttachmentKind.VIDEO, AttachmentKind.FILE)

/** The sheets over the viewer: the overflow menu, Info, the delete choice and the forward picker. */
@Composable
private fun ViewerSheets(state: AttachmentViewerUiState, viewModel: AttachmentViewerViewModel, hazeState: HazeState) {
    val message = state.message ?: return
    when (state.sheet) {
        // A window's menu stands under its button
        ViewerSheet.MENU -> if (LocalViewerLook.current == null) {
            BottomSheetModal(
                title = stringResource(R.string.chat_more_options),
                onDismiss = viewModel::onSheetDismissed,
                hazeState = hazeState,
            ) {
                ViewerMenu(message = message, item = state.item, actions = viewerActions(viewModel))
            }
        }
        ViewerSheet.INFO -> BottomSheetModal(
            title = stringResource(R.string.attachment_viewer_info),
            onDismiss = viewModel::onSheetDismissed,
            hazeState = hazeState,
        ) {
            val details = state.item?.let { message.details[it.id] }
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = Dimensions.contentPaddingHorizontal),
                verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
            ) {
                InfoRow(stringResource(if (message.own) R.string.attachment_info_sent else R.string.attachment_info_received), formatMoment(message.sentAt))
                details?.let {
                    InfoRow(stringResource(R.string.attachment_info_type), it.mediaType)
                    InfoRow(stringResource(R.string.attachment_info_size), formatFileSize(rememberPlatformContext(), it.size))
                    if (it.width != null && it.height != null) InfoRow(stringResource(R.string.attachment_info_dimensions), "${it.width} × ${it.height}")
                }
            }
        }
        ViewerSheet.DELETE -> DeleteMessagesSheet(
            count = 1,
            canDeleteForEveryone = message.canDeleteForEveryone,
            isWhistle = message.isWhistle,
            onDeleteForMe = viewModel::onDeleteForMe,
            onDeleteForEveryone = viewModel::onDeleteForEveryone,
            onDismiss = viewModel::onSheetDismissed,
            hazeState = hazeState,
        )
        ViewerSheet.FORWARD -> ForwardPickerSheet(
            sourceConversationId = viewModel.conversationId,
            messageIds = listOf(message.id),
            onDismiss = viewModel::onSheetDismissed,
            onForwarded = { viewModel.onForwarded() },
            hazeState = hazeState,
        )
        null -> Unit
    }
}

private fun viewerActions(viewModel: AttachmentViewerViewModel) = ViewerActions(
    onReply = viewModel::onReplyClick,
    onForward = viewModel::onForwardClick,
    onShare = { viewModel.onShare(it) },
    onSave = { viewModel.onSave(it) },
    onOpenWith = { viewModel.onOpenWith(it) },
    onShowInChat = viewModel::onShowInChat.takeUnless { viewModel.fromChat },
    onAllMedia = viewModel::onAllMedia,
    onInfo = viewModel::onInfoClick,
    onDelete = viewModel::onDeleteClick,
)

/** Every action of the message on screen, Delete last, each only where it is offered. */
@Composable
internal fun ViewerMenu(message: ViewerMessage, item: AttachmentUi?, actions: ViewerActions) {
    val exportable = item?.takeIf { AttachmentAction.EXPORT in it.actions }
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = Dimensions.paddingSmall)) {
        if (message.canReply) ChatMenuItem(stringResource(R.string.chat_reply_action), NyxIcons.ArrowBackUp, actions.onReply)
        if (message.canForward) ChatMenuItem(stringResource(R.string.message_action_forward), NyxIcons.Send, actions.onForward)
        exportable?.let {
            ChatMenuItem(stringResource(R.string.attachment_viewer_share), NyxIcons.Share, { actions.onShare(it.id) })
            ChatMenuItem(stringResource(R.string.attachment_viewer_save), NyxIcons.Download, { actions.onSave(it.id) })
        }
        // The export policy offers "Open with" for a video or a file, never for a picture
        exportable?.takeIf { it.kind in OPEN_WITH_KINDS }?.let {
            ChatMenuItem(stringResource(R.string.attachment_export_open_with), NyxIcons.ExternalLink, { actions.onOpenWith(it.id) })
        }
        actions.onShowInChat?.let { ChatMenuItem(stringResource(R.string.attachment_viewer_show_in_chat), NyxIcons.MessageCircle, it) }
        ChatMenuItem(stringResource(R.string.chat_menu_action_media), NyxIcons.Photo, actions.onAllMedia)
        ChatMenuItem(stringResource(R.string.attachment_viewer_info), NyxIcons.InfoCircle, actions.onInfo)
        if (message.canDelete) ChatMenuItem(stringResource(R.string.chat_menu_action_delete), NyxIcons.Trash, actions.onDelete)
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium, color = NyxTheme.colors.contentSecondary)
        Text(text = value, style = MaterialTheme.typography.bodyMedium, color = NyxTheme.colors.content, textAlign = TextAlign.End)
    }
}

/**
 * The items of the message side by side, swiped through (`docs/protocols/attachments.md`, "On the device"). The
 * page the swipe settles on becomes the item on screen, which the top bar's menu, the download and
 * the player follow. Only that page owns the player; the others show their picture, or a video's
 * poster, until they are reached.
 */
@Composable
private fun ViewerPager(
    state: AttachmentViewerUiState,
    pagerState: PagerState,
    onPageSelected: (Int) -> Unit,
    onTogglePlayback: () -> Unit,
    onSeek: (Float) -> Unit,
    onDownloadClick: (String) -> Unit,
    onTap: () -> Unit,
    onToggleMute: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnPageSelected by rememberUpdatedState(onPageSelected)
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }.collect { currentOnPageSelected(it) }
    }
    // The item on screen can move without a swipe, when the one it stood on drops out of the list
    LaunchedEffect(state.index, state.items.size) {
        if (state.index in 0 until pagerState.pageCount && pagerState.currentPage != state.index && !pagerState.isScrollInProgress) {
            pagerState.scrollToPage(state.index)
        }
    }

    HorizontalPager(
        state = pagerState,
        modifier = modifier.fillMaxSize(),
        key = { page -> state.items[page].id },
    ) { page ->
        val item = state.items[page]
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) { detectTapGestures(onTap = { onTap() }) },
            contentAlignment = Alignment.Center,
        ) {
            when {
                item.kind == AttachmentKind.IMAGE -> ImageViewer(item = item, onTap = onTap, onDownloadClick = { onDownloadClick(item.id) })
                item.kind == AttachmentKind.VIDEO && item.id == state.item?.id -> VideoViewer(
                    item = item,
                    video = state.video,
                    playback = state.playback,
                    muted = state.muted,
                    onTogglePlayback = onTogglePlayback,
                    onSeek = onSeek,
                    onToggleMute = onToggleMute,
                    onDownloadClick = { onDownloadClick(item.id) },
                )
                item.kind == AttachmentKind.VIDEO -> VideoPoster(item)
                // A voice note plays in its bubble and a file never opens here
                else -> StatusMessage(text = stringResource(R.string.attachment_state_unopenable))
            }
        }
    }
}

/** A video that is not on screen yet: its poster, when it has one, so a swipe shows what is coming. */
@Composable
private fun VideoPoster(item: AttachmentUi) {
    item.previewRef?.let { ref ->
        AttachmentImage(
            model = ref,
            contentDescription = stringResource(R.string.attachment_content_desc_video),
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit,
        )
    }
}

/** "Photo" or "Video"; a file would show its name, were one ever routed here. */
@Composable
private fun viewerTitle(item: AttachmentUi): String = when (item.kind) {
    AttachmentKind.IMAGE -> stringResource(R.string.attachment_preview_photo)
    AttachmentKind.VIDEO -> stringResource(R.string.attachment_preview_video)
    AttachmentKind.VOICE -> stringResource(R.string.attachment_preview_voice)
    AttachmentKind.FILE -> item.name ?: stringResource(R.string.attachment_preview_file)
}

/**
 * Back button plus the title, as the organisation detail and the member picker draw theirs, and
 * at the end the "More options" button of the chat header when [onMoreClick] is given.
 */
@Composable
private fun ViewerHeader(
    title: String,
    subtitle: String?,
    subtitleDescription: String?,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    onMoreClick: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(Dimensions.spacingSmall),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
    ) {
        IconButton(
            onClick = onBackClick,
            modifier = Modifier
                .size(Dimensions.minTouchTarget)
                .semantics { role = Role.Button },
        ) {
            NyxIcon(
                glyph = NyxIcons.ChevronLeft,
                contentDescription = stringResource(R.string.content_desc_back),
                tint = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.size(Dimensions.iconSizeMedium),
            )
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            subtitle?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = WhistleDefaults.SUPPORTING_ALPHA),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { subtitleDescription?.let { contentDescription = it } },
                )
            }
        }

        onMoreClick?.let { onClick ->
            IconButton(
                onClick = onClick,
                modifier = Modifier
                    .size(Dimensions.minTouchTarget)
                    .semantics { role = Role.Button },
            ) {
                NyxIcon(
                    glyph = NyxIcons.DotsVertical,
                    contentDescription = stringResource(R.string.chat_more_options),
                    tint = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.size(Dimensions.iconSizeMedium),
                )
            }
        }
    }
}

/**
 * The image, decoded to the screen, pinch-zoomable up to [MAX_ZOOM] and pannable while zoomed; a
 * double tap puts it back. Until the content is here, the state line and, for a remote item, the
 * Download control.
 */
@Composable
private fun ImageViewer(
    item: AttachmentUi,
    onTap: () -> Unit,
    onDownloadClick: () -> Unit,
) {
    val ref = item.contentRef
    if (ref == null) {
        PendingContent(item = item, onDownloadClick = onDownloadClick)
        return
    }

    var scale by remember(ref) { mutableFloatStateOf(1f) }
    var offset by remember(ref) { mutableStateOf(Offset.Zero) }
    var failure by remember(ref) { mutableStateOf<AttachmentStatus?>(null) }
    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        scale = (scale * zoomChange).coerceIn(1f, MAX_ZOOM)
        offset = if (scale > 1f) offset + panChange else Offset.Zero
    }

    failure?.let { reason ->
        StatusMessage(text = statusText(reason, item.claimedKind))
        return
    }

    val look = LocalViewerLook.current
    val corner = look?.let { RoundedCornerShape(it.corner) }
    AttachmentPicture(
        item = item,
        ref = ref,
        contentDescription = stringResource(R.string.attachment_content_desc_photo),
        onBubble = MaterialTheme.colorScheme.onBackground,
        // In a window the frame is the picture's own shape, so its corners are round
        modifier = (item.aspectRatio?.takeIf { look != null }?.let { Modifier.aspectRatio(it) } ?: Modifier.fillMaxSize())
            // A drag at rest is the pager's swipe; it pans only once the picture is zoomed in
            .transformable(transformState, canPan = { scale > 1f })
            .pointerInput(ref) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = {
                        scale = if (scale > 1f) 1f else DOUBLE_TAP_ZOOM
                        offset = Offset.Zero
                    },
                )
            }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
                if (corner != null) {
                    shape = corner
                    clip = true
                }
            },
        contentScale = ContentScale.Fit,
        onError = { message -> failure = imageFailure(message) },
    )
}

/**
 * The video on the surface of its platform, with play, pause, the position and the download's
 * progress while the file is still growing under it.
 */
@Composable
private fun VideoViewer(
    item: AttachmentUi,
    video: VideoSurface?,
    playback: PlaybackUi?,
    muted: Boolean,
    onTogglePlayback: () -> Unit,
    onSeek: (Float) -> Unit,
    onToggleMute: () -> Unit,
    onDownloadClick: () -> Unit,
) {
    if (video == null) {
        PendingContent(item = item, onDownloadClick = onDownloadClick)
        return
    }

    val look = LocalViewerLook.current
    if (look != null) {
        // The controls lie on the foot of the video, which takes the room it is given
        Box(Modifier.aspectRatio(item.aspectRatio ?: AttachmentBubbleDefaults.DEFAULT_ASPECT_RATIO).clip(RoundedCornerShape(look.corner))) {
            video.Draw(Modifier.fillMaxSize())
            val duration = playback?.durationMs?.takeIf { it > 0L } ?: item.durationMs ?: 0L
            Column(Modifier.align(Alignment.BottomCenter), horizontalAlignment = Alignment.CenterHorizontally) {
                item.status?.let { StatusMessage(text = statusText(it, item.claimedKind)) }
                look.videoControls(ViewerVideoUi(playback, duration, muted, onTogglePlayback, onSeek, onToggleMute), Modifier)
            }
        }
        return
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
    ) {
        video.Draw(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(item.aspectRatio ?: AttachmentBubbleDefaults.DEFAULT_ASPECT_RATIO),
        )

        val isPlaying = playback?.isPlaying == true
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimensions.paddingMedium),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
        ) {
            IconButton(
                onClick = onTogglePlayback,
                modifier = Modifier
                    .size(Dimensions.minTouchTarget)
                    .semantics { role = Role.Button },
            ) {
                NyxIcon(
                    glyph = if (isPlaying) NyxIcons.PlayerPause else NyxIcons.PlayerPlay,
                    contentDescription = stringResource(if (isPlaying) R.string.attachment_action_pause else R.string.attachment_action_play),
                    tint = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.size(Dimensions.iconSizeMedium),
                )
            }

            if (canSeekVideo) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(Dimensions.minTouchTarget)
                        .pointerInput(onSeek) { detectTapGestures { tap -> onSeek((tap.x / size.width).coerceIn(0f, 1f)) } },
                    contentAlignment = Alignment.Center,
                ) {
                    ProgressTrack(playback, Modifier.fillMaxWidth())
                }
            } else {
                ProgressTrack(playback, Modifier.weight(1f))
            }

            Text(
                text = stringResource(
                    R.string.attachment_playback_time,
                    formatPlaybackTime(playback?.positionMs ?: 0L),
                    formatPlaybackTime(playback?.durationMs?.takeIf { it > 0L } ?: item.durationMs ?: 0L),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = WhistleDefaults.SUPPORTING_ALPHA),
            )
        }

        item.status?.let { status ->
            Text(
                text = statusText(status, item.claimedKind),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = WhistleDefaults.SUPPORTING_ALPHA),
            )
        }
    }
}

@Composable
private fun ProgressTrack(playback: PlaybackUi?, modifier: Modifier) {
    LinearProgressIndicator(
        progress = { playback?.progress ?: 0f },
        modifier = modifier,
        color = MaterialTheme.colorScheme.onBackground,
        trackColor = MaterialTheme.colorScheme.onBackground.copy(alpha = AttachmentBubbleDefaults.TRACK_ALPHA),
    )
}

/** What a key does to the video on screen: Space plays or pauses, Left and Right move it by [SEEK_STEP_MS], M mutes; whether the key was one of them. */
private fun videoKey(key: Key, onTogglePlayback: () -> Unit, onSeekBy: (Long) -> Unit, onToggleMute: () -> Unit): Boolean {
    when (key) {
        Key.Spacebar -> onTogglePlayback()
        Key.DirectionLeft -> onSeekBy(-SEEK_STEP_MS)
        Key.DirectionRight -> onSeekBy(SEEK_STEP_MS)
        Key.M -> onToggleMute()
        else -> return false
    }
    return true
}

/** Where an item that is not viewable yet stands: the ring while it moves, the Download control while it waits, the state line otherwise. */
@Composable
private fun PendingContent(
    item: AttachmentUi,
    onDownloadClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
    ) {
        when {
            item.progress != null -> CircularProgressIndicator(
                progress = { item.progress },
                color = MaterialTheme.colorScheme.onBackground,
                trackColor = MaterialTheme.colorScheme.onBackground.copy(alpha = AttachmentBubbleDefaults.TRACK_ALPHA),
            )
            AttachmentAction.DOWNLOAD in item.actions -> IconButton(
                onClick = onDownloadClick,
                modifier = Modifier
                    .size(Dimensions.minTouchTarget)
                    .semantics { role = Role.Button },
            ) {
                NyxIcon(
                    glyph = NyxIcons.Download,
                    contentDescription = stringResource(R.string.attachment_action_download),
                    tint = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.size(Dimensions.attachmentOverlayIconSize),
                )
            }
        }
        item.status?.let { status ->
            StatusMessage(text = statusText(status, item.claimedKind))
        }
    }
}

@Composable
private fun StatusMessage(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onBackground.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = Dimensions.contentPaddingHorizontal),
    )
}

/** How far an image zooms in. */
private const val MAX_ZOOM = 4f

/** Where a double tap on an image at rest zooms to. */
private const val DOUBLE_TAP_ZOOM = 2f

/** How far down, in dp, a drag closes the viewer. */
private const val CLOSE_DRAG = 120

private const val CAPTION_MAX_LINES = 4

/** How far Left and Right move a video, in milliseconds. */
private const val SEEK_STEP_MS = 5_000L
