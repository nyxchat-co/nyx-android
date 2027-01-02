package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.ui.chat.AttachmentOrigin
import com.nyx.nyxchat.ui.chat.PendingAttachment
import com.nyx.nyxchat.ui.chat.PendingVoiceNote
import com.nyx.nyxchat.ui.chat.PlaybackUi
import com.nyx.nyxchat.ui.chat.fitWaveform
import com.nyx.nyxchat.ui.chat.formatPlaybackTime
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.formatFileSize
import com.nyx.nyxchat.ui.settings.components.SettingsToggleRow
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.utils.rememberPlatformContext

/**
 * What the composer holds to send (`docs/protocols/attachments.md`, "On the device" step 1), above the text field: one chip
 * per item, with the item's kind as its glyph, its name as the provider gives it (or what it is,
 * for what the camera made and a pick the provider does not name), its size, and a remove button
 * that names the item too, so several picked files read apart.
 *
 * "Send as file" is a choice per photo: tapping a picked photo's chip opens its own toggle
 * row under the strip, and the chip's glyph becomes a file's while the choice is on. The row goes
 * with the chip when the item is removed. A camera photo offers no such choice: the frame is the
 * metadata-free picture the camera produced, with no original to keep. The chips show a glyph, not
 * a thumbnail: a pick is decoded only by the preparer, behind its caps. The caller supplies
 * the surface the strip sits on; this is layout only.
 *
 * A recorded voice note ([voiceNote] "Voice") goes alone, so it comes with no other item: its
 * chip says "Voice message" and its length, and its remove button discards it ([onRemoveVoiceNote]).
 *
 * A photo that goes as a photo ([PendingAttachment.editable]) has an edit button when [onEdit] is
 * given: it opens the media editor (`docs/protocols/attachments.md`) on that photo.
 *
 * In a whistle thread no chip offers "Send as file" ([offersSendAsFile] false: every photo there is
 * re-encoded), and [warning], the voice warning of the attachments protocol, stands under a held voice note's chip
 * for as long as the composer holds it.
 *
 * A voice note is one short row, not a strip: the chip and the warning each take their own
 * [surface], so the caller puts no balloon around them, and a warning that wraps does not turn
 * into one. The remove button leads the chip, where the messengers put it.
 *
 * A held voice note plays before it is sent when [onVoicePlay] is given: its chip becomes a player
 * row with the play control, the waveform as a seekable track, the time and, once it is open, the
 * speed chip, the same pieces as a sent note's bubble. [voicePlayback] is the chat's one player's
 * state, already narrowed to this note.
 *
 * @param voicePlayback where the held voice note stands while it is open; null when it is not. A lambda, read by the player row alone, so the strip does not recompose with every tick.
 * @param onEdit a chip's edit button; null leaves the chips without one.
 * @param onVoicePlay the play or pause control; null leaves the chip a label only.
 * @param onVoiceSeek a tap or a drag on the track, as a fraction of the note's length.
 * @param onVoiceSpeedCycle a tap on the speed chip.
 * @param viewOnceOffered whether the "View once" row shows: the selection can go view-once, or the switch is on.
 * @param viewOnce the state of that row.
 * @param onViewOnceChange the row was flipped.
 * @param surface the glass a voice note's chip and its warning stand on, given the shape to clip
 *   to; the caller owns the haze, so the default draws none.
 */
@Composable
fun AttachmentSelectionStrip(
    items: List<PendingAttachment>,
    onRemove: (PendingAttachment) -> Unit,
    onSendAsFileChange: (PendingAttachment, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onEdit: ((PendingAttachment) -> Unit)? = null,
    voiceNote: PendingVoiceNote? = null,
    onRemoveVoiceNote: () -> Unit = {},
    voicePlayback: () -> PlaybackUi? = { null },
    onVoicePlay: (() -> Unit)? = null,
    onVoiceSeek: (Float) -> Unit = {},
    onVoiceSpeedCycle: () -> Unit = {},
    offersSendAsFile: Boolean = true,
    viewOnceOffered: Boolean = false,
    viewOnce: Boolean = false,
    onViewOnceChange: (Boolean) -> Unit = {},
    warning: String? = null,
    surface: @Composable (Modifier, Shape) -> Modifier = { chip, _ -> chip },
) {
    // The chip whose "Send as file" row is open, by source; it closes with the item
    var openSourceUri by remember { mutableStateOf<String?>(null) }
    val open = items.firstOrNull { it.sourceUri == openSourceUri && offersSendAsFile && it.offersSendAsFile }

    Column(modifier = modifier.fillMaxWidth()) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = Dimensions.paddingSmall),
            horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
        ) {
            if (voiceNote != null) {
                item(key = VOICE_NOTE_KEY) {
                    val label = stringResource(R.string.attachment_strip_voice, formatPlaybackTime(voiceNote.durationMs))
                    if (onVoicePlay != null) {
                        VoiceNotePlayer(
                            note = voiceNote,
                            removeLabel = label,
                            readPlayback = voicePlayback,
                            onPlay = onVoicePlay,
                            onSeek = onVoiceSeek,
                            onSpeedCycle = onVoiceSpeedCycle,
                            onRemove = onRemoveVoiceNote,
                            // Its own width: the track needs a bound to fill, and a row of one is no wider than the strip
                            modifier = Modifier.fillParentMaxWidth().then(surface(Modifier, VOICE_PLAYER_SHAPE)),
                        )
                    } else {
                        SelectionChip(
                            icon = NyxIcons.Microphone,
                            iconDescription = null,
                            label = label,
                            sizeText = null,
                            isOpen = false,
                            onClick = null,
                            onRemove = onRemoveVoiceNote,
                            modifier = surface(Modifier, CircleShape),
                            removeFirst = true,
                        )
                    }
                }
            }
            items(items = items, key = { it.sourceUri }) { item ->
                AttachmentChip(
                    item = item,
                    isOpen = item.sourceUri == open?.sourceUri,
                    onClick = if (offersSendAsFile && item.offersSendAsFile) {
                        { openSourceUri = if (openSourceUri == item.sourceUri) null else item.sourceUri }
                    } else {
                        null
                    },
                    onEdit = onEdit?.takeIf { item.editable }?.let { edit -> { edit(item) } },
                    onRemove = { onRemove(item) },
                )
            }
        }

        if (open != null) {
            SettingsToggleRow(
                label = stringResource(R.string.attachment_send_as_file_item, open.label()),
                checked = open.sendAsFile,
                onCheckedChange = { onSendAsFileChange(open, it) },
                onToggleLabel = stringResource(R.string.attachment_send_as_file),
                toggleStateDescription = stringResource(
                    if (open.sendAsFile) R.string.attachment_send_as_file_state_on else R.string.attachment_send_as_file_state_off,
                ),
                supportingText = stringResource(R.string.attachment_send_as_file_supporting),
            )
        }

        if (viewOnceOffered) {
            SettingsToggleRow(
                label = stringResource(R.string.view_once_toggle_label),
                checked = viewOnce,
                onCheckedChange = onViewOnceChange,
                onToggleLabel = stringResource(R.string.view_once_toggle_label),
                toggleStateDescription = stringResource(if (viewOnce) R.string.view_once_toggle_on else R.string.view_once_toggle_off),
                supportingText = stringResource(R.string.view_once_toggle_supporting),
            )
        }

        if (warning != null) {
            Text(
                text = warning,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = AttachmentDefaults.SUPPORTING_ALPHA),
                modifier = Modifier
                    .padding(horizontal = Dimensions.paddingSmall, vertical = Dimensions.spacingXSmall)
                    .then(surface(Modifier, RoundedCornerShape(Dimensions.cornerRadiusXLarge)))
                    .padding(horizontal = Dimensions.paddingMedium, vertical = Dimensions.paddingSmall),
            )
        }
    }
}

/** The voice note's chip in the strip's list, ahead of any pick. */
private const val VOICE_NOTE_KEY = "voice-note"

private val VOICE_PLAYER_SHAPE = RoundedCornerShape(Dimensions.cornerRadiusXLarge)

/**
 * The held voice note as a player: remove, play or pause, the waveform that seeks, the time and the
 * speed chip. It follows the sent note's bubble ([AttachmentItems]): a tap or a drag on the track
 * seeks, while a finger is down the time follows it and the note moves when it lifts, and the time
 * is in media time whatever the speed. A screen reader gets the track as a slider whose state is
 * the position, and the control as Play or Pause.
 */
@Composable
private fun VoiceNotePlayer(
    note: PendingVoiceNote,
    removeLabel: String,
    readPlayback: () -> PlaybackUi?,
    onPlay: () -> Unit,
    onSeek: (Float) -> Unit,
    onSpeedCycle: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val content = MaterialTheme.colorScheme.onBackground
    val playback = readPlayback()
    val isPlaying = playback?.isPlaying == true
    val durationMs = playback?.durationMs?.takeIf { it > 0L } ?: note.durationMs
    // Where a finger holds the track, until it lifts; the played position is the player's again then
    var dragFraction by remember(note.id) { mutableStateOf<Float?>(null) }
    val fraction = dragFraction ?: playback?.progress ?: 0f
    val positionMs = dragFraction?.let { (it * durationMs).toLong() } ?: playback?.positionMs ?: 0L
    val timeText = if (playback != null || dragFraction != null) {
        stringResource(R.string.attachment_playback_time, formatPlaybackTime(positionMs), formatPlaybackTime(durationMs))
    } else {
        formatPlaybackTime(durationMs)
    }

    Row(
        modifier = modifier
            .heightIn(min = Dimensions.minTouchTarget)
            .clip(VOICE_PLAYER_SHAPE)
            .background(content.copy(alpha = AttachmentDefaults.CHIP_ALPHA)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
    ) {
        RemoveButton(label = removeLabel, onRemove = onRemove)
        TileControl(
            icon = if (isPlaying) NyxIcons.PlayerPause else NyxIcons.PlayerPlay,
            label = stringResource(if (isPlaying) R.string.attachment_action_pause else R.string.attachment_action_play),
            onBubble = content,
            onClick = onPlay,
            diameter = Dimensions.attachmentFileIconTile,
            iconSize = Dimensions.iconSizeSmall,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = Dimensions.spacingSmall),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
        ) {
            SeekTrack(
                fraction = fraction,
                enabled = durationMs > 0L,
                description = stringResource(R.string.attachment_content_desc_voice_position),
                // Not re-announced with every tick while it plays
                stateText = timeText.takeUnless { isPlaying },
                onPreview = { dragFraction = it },
                onSeek = onSeek,
                onLongPress = null,
            ) {
                val waveform = note.waveform
                if (waveform != null) {
                    BoxWithConstraints {
                        val bars = waveformBarsFor(maxWidth)
                        WaveformBars(levels = remember(waveform, bars) { fitWaveform(waveform, bars) }, progress = fraction, onBubble = content)
                    }
                } else {
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(Dimensions.attachmentVoiceTrackHeight),
                        color = content,
                        trackColor = content.copy(alpha = AttachmentBubbleDefaults.TRACK_ALPHA),
                    )
                }
            }
            Text(
                text = timeText,
                style = MaterialTheme.typography.bodySmall,
                color = content.copy(alpha = AttachmentDefaults.SUPPORTING_ALPHA),
            )
        }
        // A note that was never played shows no speed, as in the bubble; the end padding keeps the track off the edge
        if (playback != null) SpeedChip(speed = playback.speed, onBubble = content, onClick = onSpeedCycle)
        Spacer(Modifier.width(Dimensions.spacingSmall))
    }
}

/** One picked item's chip: [SelectionChip] with the item's glyph, name and size. */
@Composable
private fun AttachmentChip(
    item: PendingAttachment,
    isOpen: Boolean,
    onClick: (() -> Unit)?,
    onEdit: (() -> Unit)?,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val kindLabel = stringResource(item.labelRes)
    val label = item.label()
    val context = rememberPlatformContext()
    SelectionChip(
        icon = item.icon,
        // The glyph says what the item is sent as, where the label does not already: a photo
        // going as a file, or a pick the label names by its file name
        iconDescription = when {
            item.sendAsFile -> stringResource(R.string.attachment_strip_file)
            label != kindLabel -> kindLabel
            else -> null
        },
        label = label,
        sizeText = item.size?.let { formatFileSize(context, it) },
        isOpen = isOpen,
        onClick = onClick,
        onEdit = onEdit,
        onRemove = onRemove,
        modifier = modifier,
    )
}

/**
 * One pending item: its glyph, its label and size, and a remove button that names it. At least as
 * tall as a touch target, so the remove button needs no minimum forced on top of it, and taller when
 * large text needs the room. With [onClick] the chip opens its "Send as file" row, and says so when
 * tapped.
 */
@Composable
private fun SelectionChip(
    icon: NyxGlyph,
    iconDescription: String?,
    label: String,
    sizeText: String?,
    isOpen: Boolean,
    onClick: (() -> Unit)?,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
    removeFirst: Boolean = false,
    onEdit: (() -> Unit)? = null,
) {
    val sendAsFileLabel = stringResource(R.string.attachment_send_as_file)
    Row(
        modifier = modifier
            .heightIn(min = Dimensions.minTouchTarget)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.onBackground.copy(alpha = if (isOpen) AttachmentDefaults.CHIP_SELECTED_ALPHA else AttachmentDefaults.CHIP_ALPHA))
            .then(
                if (onClick != null) {
                    Modifier
                        .clickable(onClickLabel = sendAsFileLabel, role = Role.Button, onClick = onClick)
                        .semantics { selected = isOpen }
                } else {
                    Modifier
                },
            )
            .padding(start = if (removeFirst) 0.dp else Dimensions.paddingMedium, end = if (removeFirst) Dimensions.paddingMedium else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
    ) {
        if (removeFirst) RemoveButton(label = label, onRemove = onRemove)
        NyxIcon(
            glyph = icon,
            contentDescription = iconDescription,
            tint = MaterialTheme.colorScheme.onBackground.copy(alpha = AttachmentDefaults.SUPPORTING_ALPHA),
            modifier = Modifier.size(Dimensions.iconSizeSmall),
        )
        Column(modifier = Modifier.widthIn(max = Dimensions.attachmentChipLabelMaxWidth)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (sizeText != null) {
                Text(
                    text = sizeText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = AttachmentDefaults.SUPPORTING_ALPHA),
                    maxLines = 1,
                )
            }
        }
        if (onEdit != null) EditButton(label = label, onEdit = onEdit)
        if (!removeFirst) RemoveButton(label = label, onRemove = onRemove)
    }
}

/** The chip's edit button, which opens the media editor on the photo; named for the item like the remove button. */
@Composable
private fun EditButton(label: String, onEdit: () -> Unit) {
    IconButton(
        onClick = onEdit,
        modifier = Modifier
            .size(Dimensions.minTouchTarget)
            .semantics { role = Role.Button },
    ) {
        NyxIcon(
            glyph = NyxIcons.Pencil,
            contentDescription = stringResource(R.string.editor_edit_item, label),
            tint = MaterialTheme.colorScheme.onBackground.copy(alpha = AttachmentDefaults.SUPPORTING_ALPHA),
            modifier = Modifier.size(Dimensions.iconSizeSmall),
        )
    }
}

/** The chip's remove button, named for the item so several read apart. */
@Composable
private fun RemoveButton(label: String, onRemove: () -> Unit) {
    IconButton(
        onClick = onRemove,
        modifier = Modifier
            .size(Dimensions.minTouchTarget)
            .semantics { role = Role.Button },
    ) {
        NyxIcon(
            glyph = NyxIcons.X,
            contentDescription = stringResource(R.string.content_desc_attachment_remove, label),
            tint = MaterialTheme.colorScheme.onBackground.copy(alpha = AttachmentDefaults.SUPPORTING_ALPHA),
            modifier = Modifier.size(Dimensions.iconSizeSmall),
        )
    }
}

/** The chip's label: the provider's name for a pick, or what the item is when it has none. */
@Composable
internal fun PendingAttachment.label(): String = displayName?.takeIf { it.isNotBlank() } ?: stringResource(labelRes)

/** What the item is, by its origin and kind, for an item with no name of its own. */
internal val PendingAttachment.labelRes: Int
    get() = when {
        origin == AttachmentOrigin.CAMERA && kind == AttachmentKind.VIDEO -> R.string.attachment_strip_camera_video
        origin == AttachmentOrigin.CAMERA -> R.string.attachment_strip_camera_photo
        kind == AttachmentKind.IMAGE -> R.string.attachment_strip_photo
        kind == AttachmentKind.VIDEO -> R.string.attachment_strip_video
        else -> R.string.attachment_strip_file
    }

/** The glyph for what the item is sent as: a photo sent as a file shows the file's. */
internal val PendingAttachment.icon: NyxGlyph
    get() = when {
        sendAsFile || kind == AttachmentKind.FILE -> NyxIcons.FileDescription
        origin == AttachmentOrigin.CAMERA && kind == AttachmentKind.VIDEO -> NyxIcons.Video
        origin == AttachmentOrigin.CAMERA -> NyxIcons.Camera
        kind == AttachmentKind.VIDEO -> NyxIcons.Video
        else -> NyxIcons.Photo
    }
