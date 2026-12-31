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
 * name and a muted mark, and the accent ring while they speak. A tile [inStrip] has room for the name only, and reads out the
 * whole label.
 */
@Composable
internal fun ParticipantTile(tile: TileModel, video: GroupCallVideo, showVideo: Boolean, modifier: Modifier = Modifier, inStrip: Boolean = false, onClick: (() -> Unit)? = null) {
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
            val spoken = if (inStrip) Modifier.semantics { contentDescription = tile.label } else Modifier
            NameLine(if (inStrip) tile.name else tile.label, tile.name, MaterialTheme.typography.labelMedium, Modifier.padding(start = Dimensions.spacingXSmall).then(spoken))
        }
    }
}

/** A line that says who is shown. Where it is too long the name in it is shortened first, and what the line says beside the name only where that alone does not fit. */
@Composable
internal fun NameLine(text: String, name: String, style: TextStyle, modifier: Modifier = Modifier) {
    val at = if (text == name) -1 else text.indexOf(name)
    val color = NyxTheme.colors.content
    if (at < 0) {
        Text(text = text, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier)
        return
    }
    // Read by a screen reader as one label
    Row(modifier.semantics(mergeDescendants = true) { contentDescription = text }) {
        if (at > 0) Text(text = text.substring(0, at), style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(text = name, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        Text(text = text.substring(at + name.length), style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The one screen of the call, drawn whole and large, with the name of whoever shares it. */
@Composable
internal fun ScreenTile(sharer: GroupCallParticipant, video: GroupCallVideo, modifier: Modifier = Modifier) {
    Box(modifier = modifier.clip(TileShape).background(NyxTheme.colors.content.copy(alpha = TILE_FILL_ALPHA))) {
        PinchZoom(Modifier.fillMaxSize()) {
            NativeVideo(sharer.pid, { context -> video.createScreenView(context, sharer.pid) }, video::release, Modifier.fillMaxSize())
        }
        NameLine(
            text = stringResource(R.string.gcall_screen_of, shownName(sharer)),
            name = sharer.name,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.align(Alignment.BottomStart).padding(Dimensions.spacingSmall),
        )
    }
}

@Composable
private fun ParticipantVideo(video: GroupCallVideo, pid: String?, modifier: Modifier) {
    NativeVideo(pid, { context -> video.createView(context, pid) }, video::release, modifier)
}
