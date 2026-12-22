package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendFailure
import com.nyx.nyxchat.ui.chat.AttachmentAction
import com.nyx.nyxchat.ui.chat.AttachmentStatus
import com.nyx.nyxchat.ui.chat.AttachmentUi
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.formatFileSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.utils.rememberPlatformContext

// What an attachment tile shows of its transfer: the overlay, the control, the ring and the
// status texts.

/**
 * What sits over a picture while it is not simply there: the ring while bytes move, the Download
 * control with the size for a remote item, the broken-picture glyph when the content could not be
 * decoded, and a scrim under the Download control so it reads over any thumbnail.
 */
@Composable
internal fun BoxScope.TileOverlay(
    item: AttachmentUi,
    onBubble: Color,
    failure: AttachmentStatus?,
    onAction: (AttachmentUi, AttachmentAction) -> Unit,
) {
    when {
        failure != null -> Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background.copy(alpha = AttachmentBubbleDefaults.SCRIM_ALPHA)),
            contentAlignment = Alignment.Center,
        ) {
            NyxIcon(
                glyph = NyxIcons.PhotoOff,
                contentDescription = statusText(failure, item.claimedKind),
                tint = onBubble.copy(alpha = AttachmentBubbleDefaults.FAILED_PICTURE_ALPHA),
                modifier = Modifier.size(Dimensions.attachmentOverlayIconSize),
            )
        }

        item.progress != null -> TransferRing(
            progress = item.progress,
            onBubble = onBubble,
            modifier = Modifier.align(Alignment.Center),
            onCancel = cancelDownload(item, onAction),
        )

        AttachmentAction.DOWNLOAD in item.actions -> Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background.copy(alpha = AttachmentBubbleDefaults.SCRIM_ALPHA)),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            TileControl(
                icon = NyxIcons.Download,
                label = stringResource(R.string.attachment_action_download),
                onBubble = onBubble,
                onClick = { onAction(item, AttachmentAction.DOWNLOAD) },
            )
            Text(
                text = formatFileSize(rememberPlatformContext(), item.size),
                style = MaterialTheme.typography.bodySmall,
                color = onBubble,
            )
        }
    }
}

/** A round glass control in a tile: Download, Play, Pause. The touch target stays full size when the circle is smaller. */
@Composable
internal fun TileControl(
    icon: NyxGlyph,
    label: String,
    onBubble: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    diameter: Dp = Dimensions.minTouchTarget,
    iconSize: Dp = Dimensions.iconSizeMedium,
) {
    Box(
        modifier = modifier
            .size(Dimensions.minTouchTarget)
            .clip(CircleShape)
            .clickable(onClickLabel = label, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(diameter)
                .clip(CircleShape)
                .background(onBubble.copy(alpha = AttachmentBubbleDefaults.CONTROL_ALPHA))
                .border(Dimensions.borderWidthThin, onBubble.copy(alpha = AttachmentBubbleDefaults.BORDER_ALPHA), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            NyxIcon(
                glyph = icon,
                contentDescription = label,
                tint = onBubble,
                modifier = Modifier.size(iconSize),
            )
        }
    }
}

/**
 * The ring that shows how much of an upload or a download is done. With [onCancel], the stop on a
 * download: the ring is the control, the close glyph sits in it, and a screen reader hears
 * "Cancel download". The sender's ring has no stop: Cancel under the bubble takes the whole
 * message.
 */
@Composable
internal fun TransferRing(
    progress: Float,
    onBubble: Color,
    modifier: Modifier = Modifier,
    onCancel: (() -> Unit)? = null,
) {
    val label = stringResource(R.string.attachment_action_cancel_download)

    Box(
        modifier = modifier
            .size(Dimensions.minTouchTarget)
            .then(
                if (onCancel != null) {
                    Modifier
                        .clip(CircleShape)
                        .clickable(onClickLabel = label, role = Role.Button, onClick = onCancel)
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(
            progress = { progress },
            modifier = Modifier.size(Dimensions.attachmentProgressSize),
            color = onBubble,
            strokeWidth = Dimensions.attachmentProgressStroke,
            trackColor = onBubble.copy(alpha = AttachmentBubbleDefaults.TRACK_ALPHA),
        )
        if (onCancel != null) {
            NyxIcon(
                glyph = NyxIcons.X,
                contentDescription = label,
                tint = onBubble,
                modifier = Modifier.size(Dimensions.iconSizeSmall),
            )
        }
    }
}

/**
 * The line under a tile that says where the item stands. Nothing when the tile already
 * shows it. Failures borrow the app's inline-error red, like the row's own "Not sent".
 */
@Composable
internal fun StatusLine(
    status: AttachmentStatus?,
    kind: AttachmentKind,
    onBubble: Color,
    modifier: Modifier = Modifier,
) {
    if (status == null) return
    Text(
        modifier = modifier,
        text = statusText(status, kind),
        style = MaterialTheme.typography.bodySmall,
        color = if (status.isFailure) NyxTheme.colors.errorText else onBubble.copy(alpha = AttachmentBubbleDefaults.META_ALPHA),
    )
}

/** A problem the line shows in the error red. */
internal val AttachmentStatus.isFailure: Boolean
    get() = when (this) {
        AttachmentStatus.CORRUPT,
        AttachmentStatus.UNOPENABLE,
        AttachmentStatus.TYPE_MISMATCH,
        AttachmentStatus.NOT_ACCEPTED_BY_ORGANISATION,
        AttachmentStatus.UNOPENABLE_BY_ORGANISATION,
        -> true
        else -> false
    }

/**
 * A state whose bytes will not come right: the cell of an album carries a badge for it, and the
 * album's line ranks it over a pending one. An organisation's verdict on a source's own item is
 * not one, since the photo is still readable here; the line says it, the cell stays as it is.
 */
internal val AttachmentStatus.isTerminal: Boolean
    get() = when (this) {
        AttachmentStatus.CORRUPT,
        AttachmentStatus.UNOPENABLE,
        AttachmentStatus.TYPE_MISMATCH,
        AttachmentStatus.EXPIRED,
        AttachmentStatus.UNAVAILABLE,
        AttachmentStatus.EXPIRED_BEFORE_SENDING,
        -> true
        else -> false
    }

/** Pictures and videos are what an album gathers; a type mismatch has already turned its item into a file. */
internal val AttachmentUi.isVisual: Boolean
    get() = kind == AttachmentKind.IMAGE || kind == AttachmentKind.VIDEO

/** The attachments protocol line for why a message failed to send, under its bubble beside Retry. */
@Composable
internal fun sendFailureText(failure: AttachmentSendFailure): String = stringResource(
    when (failure) {
        AttachmentSendFailure.SOURCE_GONE -> R.string.attachment_error_source_gone
        AttachmentSendFailure.TOO_LARGE -> R.string.attachment_error_too_large
        AttachmentSendFailure.TOO_LONG -> R.string.attachment_error_too_long
        AttachmentSendFailure.PREPARE_FAILED -> R.string.attachment_error_prepare
        AttachmentSendFailure.SERVER_UNAVAILABLE -> R.string.attachment_error_server_unavailable
        AttachmentSendFailure.DAILY_LIMIT -> R.string.attachment_error_daily_limit
        AttachmentSendFailure.NOT_ACCEPTED -> R.string.attachment_error_not_accepted
    },
)

/** The attachments protocol text of [status]; the preparing line names the kind. */
@Composable
internal fun statusText(status: AttachmentStatus, kind: AttachmentKind): String = stringResource(
    when (status) {
        AttachmentStatus.PREPARING -> when (kind) {
            AttachmentKind.IMAGE -> R.string.attachment_state_preparing_photo
            AttachmentKind.VIDEO -> R.string.attachment_state_preparing_video
            AttachmentKind.VOICE -> R.string.attachment_state_preparing_voice
            AttachmentKind.FILE -> R.string.attachment_state_preparing_file
        }
        AttachmentStatus.WAITING_TO_SEND -> R.string.attachment_state_waiting_to_send
        AttachmentStatus.SENDING -> R.string.attachment_state_sending
        AttachmentStatus.DOWNLOADING -> R.string.attachment_state_downloading
        AttachmentStatus.EXPIRED -> R.string.attachment_state_expired
        AttachmentStatus.UNAVAILABLE -> R.string.attachment_state_unavailable
        AttachmentStatus.EXPIRED_BEFORE_SENDING -> R.string.attachment_state_expired_before_sending
        AttachmentStatus.CORRUPT -> R.string.attachment_state_corrupt
        AttachmentStatus.UNOPENABLE -> R.string.attachment_state_unopenable
        AttachmentStatus.TYPE_MISMATCH -> R.string.attachment_state_type_mismatch
        AttachmentStatus.NOT_ACCEPTED_BY_ORGANISATION -> R.string.attachment_error_not_accepted
        AttachmentStatus.UNOPENABLE_BY_ORGANISATION -> R.string.attachment_state_unopenable_by_organisation
    },
)

/**
 * The "Cancel" line under one of our own attachment messages whose descriptor has not left
 *, beside the retry line a failed one shows. A named control, like the retry
 * affordance, so a screen reader hears it and nothing hides behind the picture.
 */
@Composable
internal fun CancelAffordance(
    onCancelClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(R.string.attachment_action_cancel)
    val description = stringResource(R.string.attachment_action_cancel_description)

    Row(
        modifier = modifier
            .clickable(onClickLabel = description, role = Role.Button, onClick = onCancelClick)
            .sizeIn(minWidth = Dimensions.minTouchTarget, minHeight = Dimensions.minTouchTarget)
            .padding(horizontal = Dimensions.spacingXSmall),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing),
    ) {
        NyxIcon(
            glyph = NyxIcons.X,
            // The label beside it already names the action.
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = MessageItemDefaults.META_ALPHA),
            modifier = Modifier.size(Dimensions.statusIconSize),
        )

        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = MessageItemDefaults.META_ALPHA),
        )
    }
}

/**
 * What a picture that did not decode says. The attachment fetcher refuses bytes that do not fit
 * the item's kind with a reason named `TYPE_MISMATCH` (`AttachmentViewException.Reason`), and
 * that item shows as content that does not match its type; anything else, a damaged
 * chunk or a decoder refusal, is "Couldn't be opened".
 */
internal fun imageFailure(message: String?): AttachmentStatus = if (message?.startsWith(TYPE_MISMATCH_REASON) == true) {
    AttachmentStatus.TYPE_MISMATCH
} else {
    AttachmentStatus.UNOPENABLE
}

/** The name of the fetcher's type-mismatch reason, which heads its exception message. */
private const val TYPE_MISMATCH_REASON = "TYPE_MISMATCH"
