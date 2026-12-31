package com.nyx.nyxchat.ui.media

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.model.LinkPreviewImageRef
import com.nyx.nyxchat.ui.chat.AttachmentAction
import com.nyx.nyxchat.ui.chat.AttachmentExportHost
import com.nyx.nyxchat.ui.chat.AttachmentUi
import com.nyx.nyxchat.ui.chat.LinkDetector
import com.nyx.nyxchat.ui.chat.LinkOpener
import com.nyx.nyxchat.ui.chat.components.AlbumCell
import com.nyx.nyxchat.ui.chat.components.AttachmentBubbleDefaults
import com.nyx.nyxchat.ui.chat.components.AttachmentImage
import com.nyx.nyxchat.ui.chat.components.ImageTile
import com.nyx.nyxchat.ui.chat.components.LinkConfirmModal
import com.nyx.nyxchat.ui.chat.components.StatusLine
import com.nyx.nyxchat.ui.chat.components.TileControl
import com.nyx.nyxchat.ui.chat.components.TransferRing
import com.nyx.nyxchat.ui.chat.components.VideoTile
import com.nyx.nyxchat.ui.components.CenteredProgress
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.sensitiveClipEntry
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeTone
import com.nyx.nyxchat.ui.inapp.TransientNotices
import com.nyx.nyxchat.ui.platform.formatFileSize
import com.nyx.nyxchat.ui.platform.formatShortDateWithYear
import com.nyx.nyxchat.ui.platform.systemConfirmsCopy
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.tracked
import com.nyx.nyxchat.ui.whistles.components.WhistleDefaults
import com.nyx.nyxchat.utils.rememberPlatformContext
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/**
 * A conversation's "Media, links and files" screen, from its chat menu: Media is a grid of
 * thumbnails, Links the web links found in the text, Files the other attachments with name, size
 * and date, each newest first. A tap goes where it goes in the chat ([ConversationMediaViewModel]).
 *
 * The export menu and the confirmation of a link blur the screen behind them, as the viewer's do.
 */
@Composable
fun ConversationMediaScreen(
    modifier: Modifier = Modifier,
    viewModel: ConversationMediaViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = rememberPlatformContext()
    TransientNotices(viewModel.transientMessages)
    val notifier = LocalInAppNotifier.current
    LaunchedEffect(state.isGone) {
        if (state.isGone) viewModel.onBack()
    }

    // A tap on a link: the same three outcomes as in the chat (see linkTapOf). A whistle thread asks first.
    val clipboard = LocalClipboard.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var linkToConfirm by remember { mutableStateOf<String?>(null) }
    val openExternally: (String) -> Unit = { url ->
        if (linkTapOf(url, confirmsLinks = false) == LinkTap.VERIFY_OUTSIDE) {
            notifier.show(R.string.chat_link_verify_outside, NoticeTone.Info)
        } else if (!LinkOpener.open(context, url)) {
            notifier.show(R.string.chat_link_no_app, NoticeTone.Error)
        }
    }
    val confirmsLinks = state.confirmsLinks
    val onLinkClick: (String) -> Unit = { url ->
        when (linkTapOf(url, confirmsLinks)) {
            LinkTap.CONFIRM -> linkToConfirm = url
            LinkTap.OPEN, LinkTap.VERIFY_OUTSIDE -> openExternally(url)
        }
    }
    val onLinkLongClick: (String) -> Unit = { url ->
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        scope.launch {
            clipboard.setClipEntry(sensitiveClipEntry(url))
            if (!systemConfirmsCopy) {
                notifier.show(R.string.chat_link_copied, NoticeTone.Success)
            }
        }
    }

    // The screen is the blur source behind the export menu and the link's confirmation, registered only while one shows
    val hazeState = remember { HazeState() }
    val exportUi by viewModel.attachmentExport.state.collectAsStateWithLifecycle()
    val isModalVisible = exportUi.menu != null || exportUi.confirmation != null || linkToConfirm != null

    val pageModifier = modifier.then(if (isModalVisible) Modifier.hazeSource(hazeState) else Modifier)
    val window = LocalMediaWindow.current
    if (window != null) {
        window(
            MediaPageUi(state, viewModel::onBack, viewModel::onTabSelected, viewModel::onAttachmentAction, viewModel::onFileClicked, onLinkClick, onLinkLongClick, viewModel::onLoadMore, pageModifier),
        )
    } else {
        ConversationMediaContent(
            state = state,
            onBack = viewModel::onBack,
            onTabSelected = viewModel::onTabSelected,
            onAttachmentAction = viewModel::onAttachmentAction,
            onFileClick = viewModel::onFileClicked,
            onLinkClick = onLinkClick,
            onLinkLongClick = onLinkLongClick,
            onLoadMore = viewModel::onLoadMore,
            modifier = pageModifier,
        )
    }

    AttachmentExportHost(export = viewModel.attachmentExport, hazeState = hazeState)

    linkToConfirm?.let { url ->
        LinkConfirmModal(
            url = url,
            onConfirm = {
                linkToConfirm = null
                openExternally(url)
            },
            onDismiss = { linkToConfirm = null },
            hazeState = hazeState,
        )
    }
}

/** What a window draws the page from; the phone draws it with [ConversationMediaContent]. */
internal class MediaPageUi(
    val state: ConversationMediaUiState,
    val onBack: () -> Unit,
    val onTabSelected: (MediaTab) -> Unit,
    val onAttachmentAction: (AttachmentUi, AttachmentAction) -> Unit,
    val onFileClick: (AttachmentUi) -> Unit,
    val onLinkClick: (String) -> Unit,
    val onCopyLink: (String) -> Unit,
    val onLoadMore: (MediaTab) -> Unit,
    val modifier: Modifier,
)

internal val LocalMediaWindow = staticCompositionLocalOf<(@Composable (MediaPageUi) -> Unit)?> { null }

/** The screen's content for [state]: the header, the three tabs, and the chosen tab's list. */
@Composable
internal fun ConversationMediaContent(
    state: ConversationMediaUiState,
    onBack: () -> Unit,
    onTabSelected: (MediaTab) -> Unit,
    onAttachmentAction: (AttachmentUi, AttachmentAction) -> Unit,
    onFileClick: (AttachmentUi) -> Unit,
    onLinkClick: (String) -> Unit,
    onLinkLongClick: (String) -> Unit,
    onLoadMore: (MediaTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        MediaHeader(
            subtitle = state.conversation?.let { if (it.isNoteToSelf) stringResource(R.string.note_to_self_title) else it.displayName },
            onBack = onBack,
        )
        MediaTabs(selected = state.tab, onSelect = onTabSelected)
        when (state.tab) {
            MediaTab.MEDIA -> TabBody(content = state.media, tab = MediaTab.MEDIA) {
                MediaGrid(state.media, onAttachmentAction, onLoadMore = { onLoadMore(MediaTab.MEDIA) })
            }
            MediaTab.LINKS -> TabBody(content = state.links, tab = MediaTab.LINKS) {
                LinkList(state.links, onLinkClick, onLinkLongClick, onLoadMore = { onLoadMore(MediaTab.LINKS) })
            }
            MediaTab.FILES -> TabBody(content = state.files, tab = MediaTab.FILES) {
                FileList(state.files, onFileClick, onAttachmentAction, onLoadMore = { onLoadMore(MediaTab.FILES) })
            }
        }
    }
}

@Composable
private fun MediaHeader(
    subtitle: String?,
    onBack: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(Dimensions.spacingSmall),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
    ) {
        IconButton(
            onClick = onBack,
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
                text = stringResource(R.string.media_screen_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = TAB_META_ALPHA),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** The three tabs, styled as the chat list's filter chips: the chosen one glass, the others flat. */
@Composable
internal fun MediaTabs(
    selected: MediaTab,
    onSelect: (MediaTab) -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth().padding(horizontal = Dimensions.contentPaddingHorizontal, vertical = Dimensions.spacingSmall),
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MediaTab.entries.forEach { tab -> MediaTabChip(tab = tab, isSelected = tab == selected, onClick = { onSelect(tab) }) }
    }
}

@Composable
private fun MediaTabChip(
    tab: MediaTab,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val text = stringResource(tab.labelRes)
    val chipStyle = TextStyle(
        fontFamily = BricolageGrotesque,
        fontSize = TAB_FONT_SIZE,
        fontWeight = FontWeight.Normal,
        letterSpacing = tracked(TAB_LETTER_SPACING),
    )
    Box(
        modifier = Modifier.semantics(mergeDescendants = true) {
            role = Role.Tab
            this.selected = isSelected
        },
    ) {
        if (isSelected) {
            GlassButton(
                text = text,
                onClick = onClick,
                icon = null,
                size = ButtonSize.Chip,
                fitOneLine = true,
            )
        } else {
            Box(
                modifier = Modifier
                    .padding(Dimensions.buttonRingInset)
                    .background(MaterialTheme.colorScheme.onBackground.copy(alpha = TAB_FLAT_FILL_ALPHA), RoundedCornerShape(percent = TAB_SHAPE_PERCENT))
                    .clickable(onClickLabel = text, role = Role.Tab, onClick = onClick)
                    .padding(horizontal = Dimensions.chipHorizontalPadding, vertical = Dimensions.chipVerticalPadding),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = text,
                    style = chipStyle,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = TAB_TEXT_ALPHA),
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/**
 * A tab's list, or what stands in for it: the spinner while the first page loads, the empty line when
 * there are no rows. A list with no rows yet that has older ones to read (the Links tab, whose window
 * counts messages) stays drawn, under the spinner, since it is what asks for the next page.
 */
@Composable
internal fun <T> TabBody(
    content: TabContent<T>,
    tab: MediaTab,
    list: @Composable () -> Unit,
) {
    when {
        content.isLoading -> CenteredProgress(MaterialTheme.colorScheme.onBackground.copy(alpha = WhistleDefaults.PROGRESS_ALPHA), label = stringResource(R.string.media_loading))
        content.items.isEmpty() && content.hasMore -> Box(modifier = Modifier.fillMaxSize()) {
            list()
            CenteredProgress(MaterialTheme.colorScheme.onBackground.copy(alpha = WhistleDefaults.PROGRESS_ALPHA), label = stringResource(R.string.media_loading))
        }
        content.items.isEmpty() && !content.hasMore -> Box(modifier = Modifier.fillMaxSize().padding(Dimensions.screenPaddingHorizontal), contentAlignment = Alignment.Center) {
            Text(
                text = stringResource(tab.emptyRes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = TAB_META_ALPHA),
                textAlign = TextAlign.Center,
            )
        }
        else -> list()
    }
}

/**
 * Asks for the next page once the last row on screen is within [threshold] of the end of [total]
 * rows. The effect starts again for each page that lands ([rowsRead], which a window of messages
 * moves even when it adds no row), so a list that is still short of the screen's end asks again.
 */
@Composable
internal fun LoadMoreEffect(
    lastVisibleIndex: () -> Int,
    total: Int,
    rowsRead: Int,
    hasMore: Boolean,
    threshold: Int,
    onLoadMore: () -> Unit,
) {
    val ask by rememberUpdatedState(onLoadMore)
    // The rows read are part of the key, so a page that landed and left the end in reach asks again
    LaunchedEffect(total, rowsRead, hasMore) {
        if (!hasMore) return@LaunchedEffect
        snapshotFlow(lastVisibleIndex)
            .distinctUntilChanged()
            .filter { it >= total - threshold }
            .collect { ask() }
    }
}

@Composable
private fun MediaGrid(
    content: TabContent<MediaEntry>,
    onAction: (AttachmentUi, AttachmentAction) -> Unit,
    onLoadMore: () -> Unit,
) {
    val gridState = rememberLazyGridState()
    LoadMoreEffect(
        lastVisibleIndex = { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 },
        total = content.items.size,
        rowsRead = content.rowsRead,
        hasMore = content.hasMore,
        threshold = GRID_LOAD_AHEAD,
        onLoadMore = onLoadMore,
    )
    LazyVerticalGrid(
        columns = GridCells.Fixed(GRID_COLUMNS),
        state = gridState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = Dimensions.contentPaddingHorizontal, vertical = Dimensions.spacingSmall),
        horizontalArrangement = Arrangement.spacedBy(Dimensions.attachmentAlbumGap),
        verticalArrangement = Arrangement.spacedBy(Dimensions.attachmentAlbumGap),
    ) {
        items(content.items, key = { it.item.id }) { entry -> MediaCell(entry, onAction) }
    }
}

/**
 * One thumbnail, drawn by the tile the chat's albums use for a cell, so it carries the same state
 * (a blurred thumbnail until the picture decodes, the ring while it downloads, the broken-picture
 * glyph) and the same taps: the viewer for an item that is here, its export menu on a long press.
 * An item that is not here downloads on a tap anywhere on it, not only on its control.
 */
@Composable
internal fun MediaCell(
    entry: MediaEntry,
    onAction: (AttachmentUi, AttachmentAction) -> Unit,
    corner: Dp = Dimensions.cornerRadiusSmall,
) {
    val item = entry.item
    val date = formatDate(entry.timestamp)
    val label = stringResource(if (item.kind == AttachmentKind.VIDEO) R.string.media_cell_video else R.string.media_cell_photo, date)
    val download = stringResource(R.string.attachment_action_download)
    val cell = remember(item.id, label) { AlbumCell(position = 1, total = 1, onFailure = { _, _ -> }, label = label) }
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(corner))
            .then(
                if (AttachmentAction.DOWNLOAD in item.actions) {
                    Modifier.clickable(onClickLabel = download, role = Role.Button) { onAction(item, AttachmentAction.DOWNLOAD) }
                } else {
                    Modifier
                },
            ),
    ) {
        val onTile = MaterialTheme.colorScheme.onBackground
        if (item.kind == AttachmentKind.VIDEO) {
            VideoTile(item, onTile, onAction, cell)
        } else {
            ImageTile(item, onTile, onAction, cell)
        }
    }
}

@Composable
private fun LinkList(
    content: TabContent<LinkEntry>,
    onClick: (String) -> Unit,
    onLongClick: (String) -> Unit,
    onLoadMore: () -> Unit,
) {
    val listState = rememberLazyListState()
    LoadMoreEffect(
        lastVisibleIndex = { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 },
        total = content.items.size,
        rowsRead = content.rowsRead,
        hasMore = content.hasMore,
        threshold = LIST_LOAD_AHEAD,
        onLoadMore = onLoadMore,
    )
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = Dimensions.contentPaddingHorizontal, vertical = Dimensions.spacingSmall),
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
    ) {
        items(content.items, key = { it.id }) { entry -> LinkRow(entry, onClick, onLongClick) }
    }
}

/**
 * A link: its stored preview's picture and title when the message has them, the address as the
 * text has it otherwise (a look-alike host in its punycode form, as the confirmation shows it), the
 * stored description, and the site with the date. A tap opens it and a long press copies it.
 */
@Composable
private fun LinkRow(
    entry: LinkEntry,
    onClick: (String) -> Unit,
    onLongClick: (String) -> Unit,
) {
    val shape = AttachmentBubbleDefaults.tileShape
    val onSurface = MaterialTheme.colorScheme.onBackground
    val address = remember(entry.shown) { LinkDetector.displayUrl(entry.shown).first }
    val openLabel = stringResource(R.string.media_action_open_link)
    val copyLabel = stringResource(R.string.media_action_copy_link)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .combinedClickable(
                onClickLabel = openLabel,
                role = Role.Button,
                onLongClickLabel = copyLabel,
                onLongClick = { onLongClick(entry.url) },
                onClick = { onClick(entry.url) },
            )
            .border(Dimensions.borderWidthThin, onSurface.copy(alpha = AttachmentBubbleDefaults.BORDER_ALPHA), shape)
            .padding(Dimensions.spacingSmall),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
    ) {
        Box(
            modifier = Modifier
                .size(Dimensions.attachmentFileIconTile)
                .clip(shape)
                .background(onSurface.copy(alpha = AttachmentBubbleDefaults.PLACEHOLDER_ALPHA)),
            contentAlignment = Alignment.Center,
        ) {
            if (entry.hasThumb) {
                // Asked from Coil by the message id alone, as the chat's card does: the bytes reach only the isolated decoder
                AttachmentImage(
                    model = LinkPreviewImageRef(entry.messageId),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            } else {
                NyxIcon(
                    glyph = NyxIcons.Link,
                    contentDescription = null,
                    tint = onSurface,
                    modifier = Modifier.size(Dimensions.attachmentFileIconSize),
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
        ) {
            Text(
                text = entry.title ?: address,
                style = MaterialTheme.typography.bodyMedium,
                color = onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            entry.description?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = onSurface.copy(alpha = TAB_META_ALPHA),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = stringResource(R.string.media_link_meta, entry.host, formatDate(entry.timestamp)),
                style = MaterialTheme.typography.bodySmall,
                color = onSurface.copy(alpha = TAB_META_ALPHA),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun FileList(
    content: TabContent<MediaEntry>,
    onFileClick: (AttachmentUi) -> Unit,
    onAction: (AttachmentUi, AttachmentAction) -> Unit,
    onLoadMore: () -> Unit,
) {
    val listState = rememberLazyListState()
    LoadMoreEffect(
        lastVisibleIndex = { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 },
        total = content.items.size,
        rowsRead = content.rowsRead,
        hasMore = content.hasMore,
        threshold = LIST_LOAD_AHEAD,
        onLoadMore = onLoadMore,
    )
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = Dimensions.contentPaddingHorizontal, vertical = Dimensions.spacingSmall),
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
    ) {
        items(content.items, key = { it.item.id }) { entry -> FileRow(entry, onFileClick, onAction) }
    }
}

/**
 * A file: its name, its size and the date of its message, and where it stands when it is not here
 * (the ring while it downloads, Download for a remote one, the line for one that cannot be had). A
 * tap downloads a remote file and raises the export menu of one that is here, where the
 * conversation lets items out; in a whistle thread a file that is here has no tap.
 */
@Composable
private fun FileRow(
    entry: MediaEntry,
    onFileClick: (AttachmentUi) -> Unit,
    onAction: (AttachmentUi, AttachmentAction) -> Unit,
) {
    val item = entry.item
    val shape = AttachmentBubbleDefaults.tileShape
    val onSurface = MaterialTheme.colorScheme.onBackground
    val tapLabel = when {
        AttachmentAction.DOWNLOAD in item.actions -> stringResource(R.string.attachment_action_download)
        AttachmentAction.EXPORT in item.actions -> stringResource(R.string.chat_more_options)
        else -> null
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .then(if (tapLabel != null) Modifier.clickable(onClickLabel = tapLabel, role = Role.Button) { onFileClick(item) } else Modifier)
            .border(Dimensions.borderWidthThin, onSurface.copy(alpha = AttachmentBubbleDefaults.BORDER_ALPHA), shape)
            .padding(Dimensions.spacingSmall),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
    ) {
        Box(
            modifier = Modifier
                .size(Dimensions.attachmentFileIconTile)
                .background(onSurface.copy(alpha = AttachmentBubbleDefaults.PLACEHOLDER_ALPHA), shape),
            contentAlignment = Alignment.Center,
        ) {
            NyxIcon(
                glyph = NyxIcons.FileDescription,
                contentDescription = stringResource(R.string.attachment_content_desc_file),
                tint = onSurface,
                modifier = Modifier.size(Dimensions.attachmentFileIconSize),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
        ) {
            Text(
                text = item.name ?: stringResource(R.string.attachment_preview_file),
                style = MaterialTheme.typography.bodyMedium,
                color = onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.media_file_meta, formatFileSize(rememberPlatformContext(), item.size), formatDate(entry.timestamp)),
                style = MaterialTheme.typography.bodySmall,
                color = onSurface.copy(alpha = AttachmentBubbleDefaults.META_ALPHA),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            StatusLine(status = item.status, kind = item.claimedKind, onBubble = onSurface)
        }
        when {
            item.progress != null -> TransferRing(
                progress = item.progress,
                onBubble = onSurface,
                onCancel = if (AttachmentAction.CANCEL_DOWNLOAD in item.actions) {
                    { onAction(item, AttachmentAction.CANCEL_DOWNLOAD) }
                } else {
                    null
                },
            )
            AttachmentAction.DOWNLOAD in item.actions -> TileControl(
                icon = NyxIcons.Download,
                label = stringResource(R.string.attachment_action_download),
                onBubble = onSurface,
                onClick = { onAction(item, AttachmentAction.DOWNLOAD) },
            )
        }
    }
}

/** [timestamp] as a short date in the user's language and the order it uses ("12 Mar 2026"). */
@Composable
internal fun formatDate(timestamp: Long): String {
    val context = rememberPlatformContext()
    return remember(timestamp, context) { formatShortDateWithYear(context, timestamp) }
}

private const val GRID_COLUMNS = 3

/** Rows from the end at which the next page is asked for: four rows of the grid, and a few of a list. */
private const val GRID_LOAD_AHEAD = GRID_COLUMNS * 4
internal const val LIST_LOAD_AHEAD = 6

private const val TAB_META_ALPHA = 0.75f
private const val TAB_TEXT_ALPHA = 0.75f
private const val TAB_FLAT_FILL_ALPHA = 0.1f
private const val TAB_SHAPE_PERCENT = 50
private val TAB_FONT_SIZE = 16.sp
private val TAB_LETTER_SPACING = (-0.8).sp
