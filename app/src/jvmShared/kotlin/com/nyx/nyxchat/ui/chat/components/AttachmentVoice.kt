package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.chat.AttachmentAction
import com.nyx.nyxchat.ui.chat.AttachmentUi
import com.nyx.nyxchat.ui.chat.MAX_LEVEL
import com.nyx.nyxchat.ui.chat.PlaybackUi
import com.nyx.nyxchat.ui.chat.WAVEFORM_BARS
import com.nyx.nyxchat.ui.chat.formatPlaybackTime
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.currentLocale
import com.nyx.nyxchat.ui.platform.formatFileSize
import com.nyx.nyxchat.ui.platform.onSecondaryClick
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.utils.rememberPlatformContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.NumberFormat
import kotlin.math.abs

// The voice tile of an attachment bubble: play, speed, the seek track and the waveform.

/**
 * A voice note: the play or pause control, the waveform the sender recorded with it, filled as far
 * as it has played, and the time. A tap or a drag on the track seeks, playing or paused; while a
 * finger is down the time follows it and the note moves when it lifts. Once the note is open the
 * speed chip sits at the end of the row. A remote one shows the Download control in the same place;
 * one still moving shows the ring, with the stop on it while it downloads. A long press on the
 * track of a received one that is here raises its export menu.
 *
 * @param meta the message's time line, at the end of the line the duration is on.
 */
@Composable
internal fun VoiceTile(
    item: AttachmentUi,
    onBubble: Color,
    playback: PlaybackUi?,
    onAction: (AttachmentUi, AttachmentAction) -> Unit,
    onSeek: (AttachmentUi, Float) -> Unit,
    onSpeedCycle: () -> Unit,
    meta: (@Composable () -> Unit)? = null,
) {
    val isPlaying = playback?.isPlaying == true
    val durationMs = playback?.durationMs?.takeIf { it > 0L } ?: item.durationMs ?: 0L
    // Where a finger holds the track, until it lifts; the played position is the player's again then
    var dragFraction by remember(item.id) { mutableStateOf<Float?>(null) }
    val fraction = dragFraction ?: playback?.progress ?: 0f
    val positionMs = dragFraction?.let { (it * durationMs).toLong() } ?: playback?.positionMs ?: 0L
    val showsPosition = playback != null || dragFraction != null
    val timeText = if (showsPosition) {
        stringResource(R.string.attachment_playback_time, formatPlaybackTime(positionMs), formatPlaybackTime(durationMs))
    } else {
        formatPlaybackTime(durationMs)
    }

    Column(verticalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing)) {
        Row(
            modifier = Modifier
                .widthIn(min = Dimensions.attachmentVoiceMinWidth)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
        ) {
            when {
                item.progress != null -> TransferRing(progress = item.progress, onBubble = onBubble, onCancel = cancelDownload(item, onAction))
                AttachmentAction.PLAY in item.actions -> TileControl(
                    icon = if (isPlaying) NyxIcons.PlayerPause else NyxIcons.PlayerPlay,
                    label = stringResource(if (isPlaying) R.string.attachment_action_pause else R.string.attachment_action_play),
                    onBubble = onBubble,
                    onClick = { onAction(item, AttachmentAction.PLAY) },
                    diameter = Dimensions.attachmentFileIconTile,
                    iconSize = Dimensions.iconSizeSmall,
                )
                AttachmentAction.DOWNLOAD in item.actions -> TileControl(
                    icon = NyxIcons.Download,
                    label = stringResource(R.string.attachment_action_download),
                    onBubble = onBubble,
                    onClick = { onAction(item, AttachmentAction.DOWNLOAD) },
                    diameter = Dimensions.attachmentFileIconTile,
                    iconSize = Dimensions.iconSizeSmall,
                )
                else -> Box(
                    modifier = Modifier.size(Dimensions.minTouchTarget),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(Dimensions.attachmentFileIconTile)
                            .background(onBubble.copy(alpha = AttachmentBubbleDefaults.PLACEHOLDER_ALPHA), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        NyxIcon(
                            glyph = NyxIcons.PlayerPlay,
                            contentDescription = stringResource(R.string.attachment_content_desc_voice),
                            tint = onBubble.copy(alpha = AttachmentBubbleDefaults.META_ALPHA),
                            modifier = Modifier.size(Dimensions.iconSizeSmall),
                        )
                    }
                }
            }

            Column(
                // The long press sits beside the play control, so it never also starts the note
                modifier = Modifier
                    .weight(1f)
                    .exportLongPress(item, stringResource(R.string.chat_more_options), onAction),
                verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
            ) {
                SeekTrack(
                    fraction = fraction,
                    enabled = AttachmentAction.PLAY in item.actions && item.progress == null && (playback != null || durationMs > 0L),
                    description = stringResource(R.string.attachment_content_desc_voice_position),
                    stateText = timeText.takeUnless { isPlaying },
                    onPreview = { dragFraction = it },
                    onSeek = { onSeek(item, it) },
                    onLongPress = if (AttachmentAction.EXPORT in item.actions) {
                        { onAction(item, AttachmentAction.EXPORT) }
                    } else {
                        null
                    },
                ) {
                    val waveform = item.waveform
                    if (waveform != null) {
                        WaveformBars(levels = waveform, progress = fraction, onBubble = onBubble)
                    } else {
                        // A note that came with no waveform keeps a plain track
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(Dimensions.attachmentVoiceTrackHeight),
                            color = onBubble,
                            trackColor = onBubble.copy(alpha = AttachmentBubbleDefaults.TRACK_ALPHA),
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall)) {
                        Text(
                            text = timeText,
                            style = MaterialTheme.typography.bodySmall,
                            color = onBubble.copy(alpha = AttachmentBubbleDefaults.META_ALPHA),
                        )
                        if (AttachmentAction.DOWNLOAD in item.actions) {
                            Text(
                                text = formatFileSize(rememberPlatformContext(), item.size),
                                style = MaterialTheme.typography.bodySmall,
                                color = onBubble.copy(alpha = AttachmentBubbleDefaults.META_ALPHA),
                            )
                        }
                    }
                    meta?.invoke()
                }
            }

            // Its own slot at the end of the row, so the bubble keeps its width; only the track gives way
            if (playback != null) SpeedChip(speed = playback.speed, onBubble = onBubble, onClick = onSpeedCycle)
        }
        StatusLine(status = item.status, kind = item.claimedKind, onBubble = onBubble)
    }
}

/**
 * The speed of the voice note that is open, "1x" to "2x", a tap away from the next. The label is
 * the bubble's own text; the touch target is the platform minimum around it, so the chip stays small.
 */
@Composable
internal fun SpeedChip(speed: Float, onBubble: Color, onClick: () -> Unit) {
    // The activity handles locale changes itself, so the format follows the configuration
    val locale = currentLocale()
    val speedText = remember(speed, locale) { NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 1 }.format(speed) }
    val description = stringResource(R.string.attachment_content_desc_playback_speed, speedText)
    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(CircleShape)
            .border(Dimensions.borderWidthThin, onBubble.copy(alpha = AttachmentBubbleDefaults.BORDER_ALPHA), CircleShape)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Dimensions.spacingSmall, vertical = Dimensions.spacingXSmall),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.attachment_playback_speed_chip, speedText),
            style = MaterialTheme.typography.labelMedium,
            color = onBubble,
        )
    }
}

/**
 * The track of a voice note, seekable: a tap jumps there, a drag follows the finger ([onPreview]
 * reports where it is, null once it lifts) and [onSeek] gets the place it lifted at. Under RTL the
 * track runs right to left with the time. A screen reader gets it as a slider it can adjust.
 *
 * @param fraction where the note stands, 0 to 1, for the slider's value.
 * @param stateText what a screen reader says about the value, the time; null while the note plays,
 *   so it is not announced again with every tick.
 * @param onLongPress the export menu, when the note has one: this modifier takes the long press
 *   from the column around it, so it hands it on.
 */
@Composable
internal fun SeekTrack(
    fraction: Float,
    enabled: Boolean,
    description: String,
    stateText: String?,
    onPreview: (Float?) -> Unit,
    onSeek: (Float) -> Unit,
    onLongPress: (() -> Unit)?,
    content: @Composable () -> Unit,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val currentPreview by rememberUpdatedState(onPreview)
    val currentSeek by rememberUpdatedState(onSeek)
    val currentLongPress by rememberUpdatedState(onLongPress)

    val hasLongPress = onLongPress != null
    var gestures: Modifier = Modifier
    if (enabled) {
        gestures = gestures
            // One detector for tap, long press and drag, so a long press that goes on to a drag
            // raises the menu and nothing else, rather than also seeking where the finger lifts
            .pointerInput(rtl, hasLongPress) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val slop = viewConfiguration.touchSlop
                    var phase = GesturePhase.PENDING
                    withTimeoutOrNull(if (hasLongPress) viewConfiguration.longPressTimeoutMillis else Long.MAX_VALUE) {
                        while (phase == GesturePhase.PENDING) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                            when {
                                change == null || change.isConsumed -> phase = GesturePhase.CANCELLED
                                !change.pressed -> {
                                    change.consume()
                                    phase = GesturePhase.TAP
                                }
                                abs(change.position.x - down.position.x) > slop -> phase = GesturePhase.DRAG
                            }
                        }
                    }
                    when (phase) {
                        GesturePhase.TAP -> currentSeek(down.position.x.toFraction(size.width, rtl))
                        GesturePhase.DRAG -> {
                            var last = down.position.x.toFraction(size.width, rtl)
                            currentPreview(last)
                            var lifted = false
                            while (!lifted) {
                                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                                if (change == null) {
                                    currentPreview(null)
                                    return@awaitEachGesture
                                }
                                change.consume()
                                if (change.pressed) {
                                    last = change.position.x.toFraction(size.width, rtl)
                                    currentPreview(last)
                                } else {
                                    lifted = true
                                }
                            }
                            currentPreview(null)
                            currentSeek(last)
                        }
                        GesturePhase.PENDING -> {
                            // Held past the long-press time: the menu, and the rest of the gesture is its own
                            currentLongPress?.invoke()
                            do {
                                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                                change?.consume()
                            } while (change != null && change.pressed)
                        }
                        GesturePhase.CANCELLED -> Unit
                    }
                }
            }
            .then(if (hasLongPress) Modifier.onSecondaryClick { currentLongPress?.invoke() } else Modifier)
            // The track is one control: the bars or the plain bar under it are not read apart from it
            .clearAndSetSemantics {
                contentDescription = description
                if (stateText != null) stateDescription = stateText
                progressBarRangeInfo = ProgressBarRangeInfo(fraction.coerceIn(0f, 1f), 0f..1f)
                setProgress { target ->
                    currentSeek(target.coerceIn(0f, 1f))
                    true
                }
            }
    }
    Box(modifier = gestures) { content() }
}

private enum class GesturePhase { PENDING, TAP, DRAG, CANCELLED }

internal fun Float.toFraction(width: Int, rtl: Boolean): Float {
    if (width <= 0) return 0f
    val along = (this / width).coerceIn(0f, 1f)
    return if (rtl) 1f - along else along
}

/** From one bar to the next where a waveform has the composer's whole width. */
internal val WaveformPitch = 6.dp

/** How many bars a held note's track of [width] draws: a wide window gets more of them, not wider gaps. */
internal fun waveformBarsFor(width: Dp): Int = (width / WaveformPitch).toInt().coerceAtLeast(WAVEFORM_BARS)

/**
 * The waveform of a voice note as bars: each the loudest of its share of the note, the played part
 * in the bubble's content color and the rest in the track's. Filled from the start edge, so under
 * RTL the bars run right to left with the time. Decorative: the time beside it says where the
 * note stands.
 */
@Composable
internal fun WaveformBars(
    levels: List<Int>,
    progress: Float,
    onBubble: Color,
    modifier: Modifier = Modifier,
) {
    val restColor = onBubble.copy(alpha = AttachmentBubbleDefaults.TRACK_ALPHA)
    val barWidth = Dimensions.attachmentWaveformBarWidth
    val minHeight = Dimensions.attachmentWaveformBarMinHeight
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(Dimensions.attachmentWaveformHeight),
    ) {
        if (levels.isEmpty()) return@Canvas
        val pitch = size.width / levels.size
        val bar = minOf(barWidth.toPx(), pitch)
        val played = (progress.coerceIn(0f, 1f) * levels.size).toInt()
        levels.forEachIndexed { index, level ->
            val height = maxOf(minHeight.toPx(), level.coerceIn(0, MAX_LEVEL) * size.height / MAX_LEVEL)
            val slot = if (rtl) levels.size - 1 - index else index
            drawRoundRect(
                color = if (index < played) onBubble else restColor,
                topLeft = Offset(slot * pitch + (pitch - bar) / 2, (size.height - height) / 2),
                size = Size(bar, height),
                cornerRadius = CornerRadius(bar / 2),
            )
        }
    }
}
