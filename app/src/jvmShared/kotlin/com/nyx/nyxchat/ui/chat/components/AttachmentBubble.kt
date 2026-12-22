package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.ui.chat.AttachmentAction
import com.nyx.nyxchat.ui.chat.AttachmentStatus
import com.nyx.nyxchat.ui.chat.AttachmentUi
import com.nyx.nyxchat.ui.chat.MediaSummary
import com.nyx.nyxchat.ui.chat.PlaybackUi
import com.nyx.nyxchat.ui.chat.formatPlaybackTime
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.formatFileSize
import com.nyx.nyxchat.ui.platform.onSecondaryClick
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.utils.rememberPlatformContext

/**
 * The items of one attachment message inside its bubble (`docs/protocols/attachments.md`, "On the device"): one tile per
 * item, in item order, each drawn by its kind. The caption, when there is one, is the row's own
 * text under them.
 *
 * Two or more pictures and videos are drawn together as one mosaic ([AlbumGrid]) ahead of the rest.
 *
 * @param onBubble the bubble's content color; every tile draws from it, so a tile on the accent
 *   bubble and one on the glass bubble read as one language.
 * @param edgeToEdge the bubble holds nothing but these pictures and videos and has no padding, so
 *   they run to its edge at its full width and the bubble's own shape rounds them.
 * @param meta the time line drawn in the bottom corner of the pictures, for an [edgeToEdge] bubble
 *   with no caption under them; null when the time line is below.
 * @param playback where the voice note that is playing or paused stands, if it is one of these.
 * @param onAction a tap on a tile, or on the control inside it.
 * @param onSeek a tap or drag on a voice note's track, as a fraction of its length.
 * @param onSpeedCycle a tap on the speed chip of the voice note that is open.
 * @param voiceMeta the time line, drawn at the end of the duration line of a lone voice note in place of the line under the bubble.
 */
@Composable
internal fun AttachmentItems(
    media: MediaSummary,
    onBubble: Color,
    playback: PlaybackUi?,
    onAction: (AttachmentUi, AttachmentAction) -> Unit,
    modifier: Modifier = Modifier,
    onSeek: (AttachmentUi, Float) -> Unit = { _, _ -> },
    onSpeedCycle: () -> Unit = {},
    edgeToEdge: Boolean = false,
    meta: (@Composable BoxScope.() -> Unit)? = null,
    voiceMeta: (@Composable () -> Unit)? = null,
) {
    // Two or more pictures and videos make one mosaic; voice notes and files keep their own rows
    val album = media.items.filter { it.isVisual }.takeIf { it.size >= 2 }
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing),
    ) {
        if (album != null) AlbumGrid(items = album, onBubble = onBubble, onAction = onAction, edgeToEdge = edgeToEdge, meta = meta)
        media.items.forEach { item ->
            if (album != null && item.isVisual) return@forEach
            key(item.id) {
                when (item.kind) {
                    AttachmentKind.IMAGE -> ImageTile(item, onBubble, onAction, edgeToEdge = edgeToEdge, meta = meta)
                    AttachmentKind.VIDEO -> VideoTile(item, onBubble, onAction, edgeToEdge = edgeToEdge, meta = meta)
                    AttachmentKind.VOICE -> VoiceTile(item, onBubble, playback?.takeIf { it.attachmentId == item.id }, onAction, onSeek, onSpeedCycle, voiceMeta)
                    AttachmentKind.FILE -> FileTile(item, onBubble, onAction)
                }
            }
        }
    }
}

/**
 * A picture: the thumbnail blurred under it until the content decodes, then the content alone
 * (the attachments protocol: a thumbnail is not bound to the content, so it never stands in for one
 * that is here). A tap opens the viewer once the item is readable, and a long press on a received
 * one raises its export menu; a remote item carries the Download control and its size
 * instead.
 */
@Composable
internal fun ImageTile(
    item: AttachmentUi,
    onBubble: Color,
    onAction: (AttachmentUi, AttachmentAction) -> Unit,
    cell: AlbumCell? = null,
    edgeToEdge: Boolean = false,
    meta: (@Composable BoxScope.() -> Unit)? = null,
) {
    var decoded by remember(item.contentRef) { mutableStateOf(false) }
    var failure by remember(item.contentRef) { mutableStateOf<AttachmentStatus?>(null) }
    val openLabel = stringResource(R.string.attachment_action_open_photo)
    val cellLabel = cell?.let { it.label ?: stringResource(R.string.attachment_album_cell_photo, it.position, it.total) }

    Column(verticalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing)) {
        PictureFrame(
            item = item,
            onBubble = onBubble,
            showPreview = !decoded && failure == null,
            cell = cell != null,
            edgeToEdge = edgeToEdge,
            // A cell is told apart by its place in the album, which the picture alone does not say
            modifier = Modifier
                .then(if (cellLabel != null) Modifier.semantics { contentDescription = cellLabel } else Modifier)
                .tileGestures(
                    item = item,
                    tap = AttachmentAction.OPEN.takeIf { it in item.actions && failure == null },
                    tapLabel = openLabel,
                    exportLabel = stringResource(R.string.chat_more_options),
                    onAction = onAction,
                ),
        ) {
            item.contentRef?.let { ref ->
                AttachmentPicture(
                    item = item,
                    ref = ref,
                    contentDescription = if (cell == null) stringResource(R.string.attachment_content_desc_photo) else null,
                    onBubble = onBubble,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = mediaContentScale(cell != null),
                    onSuccess = {
                        decoded = true
                        cell?.onFailure?.invoke(item.id, null)
                    },
                    onError = { message ->
                        failure = imageFailure(message)
                        cell?.onFailure?.invoke(item.id, failure)
                    },
                )
            }
            TileOverlay(item = item, onBubble = onBubble, failure = failure ?: item.status.takeIf { cell != null && it?.isTerminal == true }, onAction = onAction)
            meta?.invoke(this)
        }
        // In an album the cell carries the problem as a badge and the grid one line for all
        if (cell == null) StatusLine(status = failure ?: item.status, kind = item.claimedKind, onBubble = onBubble, modifier = Modifier.statusInset(edgeToEdge))
    }
}

/**
 * A video: its poster frame blurred, the play triangle over it and its length in the corner. A tap
 * opens the viewer, while the download is still running too; a long
 * press on a received one that is here raises its export menu.
 */
@Composable
internal fun VideoTile(
    item: AttachmentUi,
    onBubble: Color,
    onAction: (AttachmentUi, AttachmentAction) -> Unit,
    cell: AlbumCell? = null,
    edgeToEdge: Boolean = false,
    meta: (@Composable BoxScope.() -> Unit)? = null,
) {
    val openLabel = stringResource(R.string.attachment_action_open_video)
    val videoLabel = cell?.let { it.label ?: stringResource(R.string.attachment_album_cell_video, it.position, it.total) }
        ?: stringResource(R.string.attachment_content_desc_video)

    Column(verticalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing)) {
        PictureFrame(
            item = item,
            onBubble = onBubble,
            showPreview = true,
            cell = cell != null,
            edgeToEdge = edgeToEdge,
            // The poster carries no label of its own, so the frame says what it is
            modifier = Modifier
                .semantics { contentDescription = videoLabel }
                .tileGestures(
                    item = item,
                    tap = AttachmentAction.OPEN.takeIf { it in item.actions },
                    tapLabel = openLabel,
                    exportLabel = stringResource(R.string.chat_more_options),
                    onAction = onAction,
                ),
        ) {
            TileOverlay(item = item, onBubble = onBubble, failure = item.status.takeIf { cell != null && it?.isTerminal == true }, onAction = onAction)
            if (AttachmentAction.OPEN in item.actions && item.progress == null) {
                // The glyph alone: the frame is the control, so no second button is announced
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(Dimensions.minTouchTarget)
                        .background(onBubble.copy(alpha = AttachmentBubbleDefaults.CONTROL_ALPHA), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    NyxIcon(
                        glyph = NyxIcons.PlayerPlay,
                        contentDescription = null,
                        tint = onBubble,
                        modifier = Modifier.size(Dimensions.attachmentOverlayIconSize),
                    )
                }
            }
            item.durationMs?.let { duration ->
                Text(
                    text = formatPlaybackTime(duration),
                    style = MaterialTheme.typography.bodySmall,
                    color = onBubble,
                    modifier = Modifier
                        // The time line, when it is on the picture, has the end corner
                        .align(if (meta == null) Alignment.BottomEnd else Alignment.BottomStart)
                        .padding(Dimensions.spacingSmall)
                        .background(
                            MaterialTheme.colorScheme.background.copy(alpha = AttachmentBubbleDefaults.SCRIM_ALPHA),
                            AttachmentBubbleDefaults.tileShape,
                        )
                        .padding(horizontal = Dimensions.spacingSmall, vertical = Dimensions.spacingXSmall),
                )
            }
            meta?.invoke(this)
        }
        if (cell == null) StatusLine(status = item.status, kind = item.claimedKind, onBubble = onBubble, modifier = Modifier.statusInset(edgeToEdge))
    }
}

/**
 * A file: a card with the document glyph, the name and the size and type; the type is what the
 * bytes were recognised as when that is not what the sender claimed. Nothing renders documents in
 * the app, so a tap on a received card that is here raises its export menu, as a long
 * press does; a remote one carries the Download control, one still coming the ring with the stop
 * on it.
 */
@Composable
private fun FileTile(
    item: AttachmentUi,
    onBubble: Color,
    onAction: (AttachmentUi, AttachmentAction) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing)) {
        Row(
            modifier = Modifier
                .widthIn(min = Dimensions.attachmentVoiceMinWidth)
                .fillMaxWidth()
                .clip(AttachmentBubbleDefaults.tileShape)
                .tileGestures(item = item, tap = null, tapLabel = null, exportLabel = stringResource(R.string.chat_more_options), onAction = onAction, tapExports = true)
                .border(Dimensions.borderWidthThin, onBubble.copy(alpha = AttachmentBubbleDefaults.BORDER_ALPHA), AttachmentBubbleDefaults.tileShape)
                .padding(Dimensions.spacingSmall),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
        ) {
            Box(
                modifier = Modifier
                    .size(Dimensions.attachmentFileIconTile)
                    .background(onBubble.copy(alpha = AttachmentBubbleDefaults.PLACEHOLDER_ALPHA), AttachmentBubbleDefaults.tileShape),
                contentAlignment = Alignment.Center,
            ) {
                NyxIcon(
                    glyph = NyxIcons.FileDescription,
                    contentDescription = stringResource(R.string.attachment_content_desc_file),
                    tint = onBubble,
                    modifier = Modifier.size(Dimensions.attachmentFileIconSize),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Dimensions.textGapTight),
            ) {
                Text(
                    text = item.name ?: stringResource(R.string.attachment_preview_file),
                    style = MaterialTheme.typography.bodyMedium,
                    color = onBubble,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = fileMeta(item),
                    style = MaterialTheme.typography.bodySmall,
                    color = onBubble.copy(alpha = AttachmentBubbleDefaults.META_ALPHA),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            when {
                item.progress != null -> TransferRing(progress = item.progress, onBubble = onBubble, onCancel = cancelDownload(item, onAction))
                AttachmentAction.DOWNLOAD in item.actions -> TileControl(
                    icon = NyxIcons.Download,
                    label = stringResource(R.string.attachment_action_download),
                    onBubble = onBubble,
                    onClick = { onAction(item, AttachmentAction.DOWNLOAD) },
                )
            }
        }
        StatusLine(status = item.status, kind = item.claimedKind, onBubble = onBubble)
    }
}

/**
 * "1.2 MB · application/pdf": the size, and the type the card prints ([AttachmentUi.shownMediaType]):
 * what the bytes were recognised as when the data layer found they are not what the descriptor
 * claims, so a "PDF" that is an app or a page says so, and the claim otherwise.
 */
@Composable
private fun fileMeta(item: AttachmentUi): String = "${formatFileSize(rememberPlatformContext(), item.size)} $META_SEPARATOR ${item.shownMediaType}"

/**
 * A tile's tap and long press: [tap] on a tap when the item offers it, and the export menu
 * on a long press of an item that offers [AttachmentAction.EXPORT]. With [tapExports], which a file
 * card sets since nothing opens it in the app, a tap raises the menu as well.
 */
private fun Modifier.tileGestures(
    item: AttachmentUi,
    tap: AttachmentAction?,
    tapLabel: String?,
    exportLabel: String,
    onAction: (AttachmentUi, AttachmentAction) -> Unit,
    tapExports: Boolean = false,
): Modifier {
    val canExport = AttachmentAction.EXPORT in item.actions
    return when {
        canExport && (tap != null || tapExports) -> combinedClickable(
            onClickLabel = if (tap != null) tapLabel else exportLabel,
            role = Role.Button,
            onLongClickLabel = exportLabel,
            onLongClick = { onAction(item, AttachmentAction.EXPORT) },
            onClick = { onAction(item, tap ?: AttachmentAction.EXPORT) },
        ).onSecondaryClick { onAction(item, AttachmentAction.EXPORT) }
        canExport -> exportLongPress(item, exportLabel, onAction)
        tap != null -> clickable(onClickLabel = tapLabel, role = Role.Button) { onAction(item, tap) }
        else -> this
    }.attachmentDragOut(item)
}

/**
 * The export menu on a long press alone, for a part of a tile whose tap does nothing: the voice
 * note's track, or a picture that did not decode. Screen readers get it as the node's long-click
 * action.
 */
internal fun Modifier.exportLongPress(item: AttachmentUi, label: String, onAction: (AttachmentUi, AttachmentAction) -> Unit): Modifier {
    if (AttachmentAction.EXPORT !in item.actions) return this
    return this
        .pointerInput(item, onAction) {
            detectTapGestures(onLongPress = { onAction(item, AttachmentAction.EXPORT) })
        }
        .onSecondaryClick { onAction(item, AttachmentAction.EXPORT) }
        .semantics {
            onLongClick(label = label) {
                onAction(item, AttachmentAction.EXPORT)
                true
            }
        }
}

/** The stop on a progress ring, when the item's download can be stopped; null leaves the ring a gauge. */
internal fun cancelDownload(item: AttachmentUi, onAction: (AttachmentUi, AttachmentAction) -> Unit): (() -> Unit)? = if (AttachmentAction.CANCEL_DOWNLOAD in item.actions) {
    { onAction(item, AttachmentAction.CANCEL_DOWNLOAD) }
} else {
    null
}

/** The line under an edge-to-edge picture sits in the bubble's padding, not against its edge. */
private fun Modifier.statusInset(edgeToEdge: Boolean): Modifier = if (edgeToEdge) padding(Dimensions.messageBubblePadding) else this

/**
 * The frame of a picture tile: the whole picture in its own shape, as wide as the bubble allows and
 * no taller than [Dimensions.attachmentMediaMaxHeight] ([fitMediaSize]), the placeholder fill, and
 * the thumbnail blurred over it while [showPreview]. A [cell] of an album fills the slot the grid
 * gives it instead, and leaves the rounding to the grid's outer edge.
 */
@Composable
private fun PictureFrame(
    item: AttachmentUi,
    onBubble: Color,
    showPreview: Boolean,
    modifier: Modifier = Modifier,
    cell: Boolean = false,
    edgeToEdge: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val sizing = if (cell) {
        Modifier.fillMaxSize()
    } else {
        val size = fitMediaSize(
            aspectRatio = item.aspectRatio,
            maxWidth = AttachmentBubbleDefaults.mediaWidth(edgeToEdge),
            maxHeight = Dimensions.attachmentMediaMaxHeight,
        )
        // The size is the most the frame takes: a bubble narrower than it (a small screen, a split window)
        // narrows the frame at the same ratio instead of squeezing its width alone.
        // An edge-to-edge picture is cut by the bubble's own shape, not by a second one inside it
        Modifier
            .widthIn(max = size.width)
            .aspectRatio(size.width / size.height)
            .then(if (edgeToEdge) Modifier else Modifier.clip(AttachmentBubbleDefaults.tileShape))
    }

    Box(
        modifier = sizing
            .background(onBubble.copy(alpha = AttachmentBubbleDefaults.PLACEHOLDER_ALPHA))
            .then(modifier),
    ) {
        if (showPreview) {
            item.previewRef?.let { ref ->
                AttachmentImage(
                    model = ref,
                    // The content image, or the tile itself, carries the spoken label
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .blur(Dimensions.attachmentThumbnailBlur),
                    contentScale = mediaContentScale(cell),
                )
            }
        }
        content()
    }
}

private const val META_SEPARATOR = "·"
