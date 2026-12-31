package com.nyx.nyxchat.ui.gcall

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.gcall.GroupCallParticipant
import com.nyx.nyxchat.domain.gcall.GroupCallVideo
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.ui.call.PinchZoom
import com.nyx.nyxchat.ui.components.AvatarImage
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.NativeVideo
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme

private val TileShape = RoundedCornerShape(16.dp)
private val TileAvatar = 64.dp
private const val TILE_FILL_ALPHA = 0.06f

/** What a tile shows: one person of the call, or ourselves ([pid] null). */
internal class TileModel(
    val key: String,
    val pid: String?,
    val name: String,
    val seed: String,
    val avatar: AvatarRef?,
    val muted: Boolean,
    val camera: Boolean,
    val speaking: Boolean,
    /** What is written under the tile; [name] is what the avatar's letters come from. */
    val label: String = name,
)

internal fun TileModel(participant: GroupCallParticipant, label: String) = TileModel(participant.pid, participant.pid, participant.name, participant.seed, participant.avatar, participant.muted, participant.camera, participant.speaking, label)

/** A member's second device is told apart from their first. */
@Composable
internal fun shownName(participant: GroupCallParticipant): String = if (participant.otherDevice) stringResource(R.string.gcall_other_device, participant.name) else participant.name

/**
 * One person of the call: their picture while their camera is on and the tile is [showVideo], else their avatar, with their
 * name and a muted mark, and the accent ring while they speak.
 */
@Composable
internal fun ParticipantTile(tile: TileModel, video: GroupCallVideo, showVideo: Boolean, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val ring = if (tile.speaking) Modifier.border(2.dp, NyxTheme.colors.accent, TileShape) else Modifier
    Box(
        modifier = modifier
            .clip(TileShape)
            .background(NyxTheme.colors.content.copy(alpha = TILE_FILL_ALPHA))
            .then(ring)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (tile.camera && showVideo) {
            ParticipantVideo(video, tile.pid, Modifier.fillMaxSize())
        } else {
            AvatarImage(name = tile.name, seed = tile.seed, avatar = tile.avatar, size = TileAvatar, cornerRadius = TileAvatar / 2, contentDescription = null)
        }
        Row(
            modifier = Modifier.align(Alignment.BottomStart).padding(Dimensions.spacingSmall),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (tile.muted) {
                val mutedLabel = stringResource(R.string.gcall_muted)
                NyxIcon(
                    glyph = NyxIcons.MicrophoneOffFilled,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp).semantics { contentDescription = mutedLabel },
                    tint = NyxTheme.colors.content,
                )
            }
            TileLabel(tile, MaterialTheme.typography.labelMedium, Modifier.padding(start = Dimensions.spacingXSmall))
        }
    }
}

/** The label of a tile on one line. Where it is too long the name is shortened, and what the label says beside the name stays whole. */
@Composable
internal fun TileLabel(tile: TileModel, style: TextStyle, modifier: Modifier = Modifier) {
    val at = if (tile.label == tile.name) -1 else tile.label.indexOf(tile.name)
    val color = NyxTheme.colors.content
    if (at < 0) {
        Text(text = tile.label, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier)
        return
    }
    // Read by a screen reader as one label
    Row(modifier.semantics(mergeDescendants = true) {}) {
        if (at > 0) Text(text = tile.label.substring(0, at), style = style, color = color, maxLines = 1)
        Text(text = tile.name, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        Text(text = tile.label.substring(at + tile.name.length), style = style, color = color, maxLines = 1)
    }
}

/** The one screen of the call, drawn whole and large, with the name of whoever shares it. */
@Composable
internal fun ScreenTile(sharer: GroupCallParticipant, video: GroupCallVideo, modifier: Modifier = Modifier) {
    Box(modifier = modifier.clip(TileShape).background(NyxTheme.colors.content.copy(alpha = TILE_FILL_ALPHA))) {
        PinchZoom(Modifier.fillMaxSize()) {
            NativeVideo(sharer.pid, { context -> video.createScreenView(context, sharer.pid) }, video::release, Modifier.fillMaxSize())
        }
        Text(
            text = stringResource(R.string.gcall_screen_of, shownName(sharer)),
            style = MaterialTheme.typography.labelMedium,
            color = NyxTheme.colors.content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomStart).padding(Dimensions.spacingSmall),
        )
    }
}

@Composable
private fun ParticipantVideo(video: GroupCallVideo, pid: String?, modifier: Modifier) {
    NativeVideo(pid, { context -> video.createView(context, pid) }, video::release, modifier)
}
