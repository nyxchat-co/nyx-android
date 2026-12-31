package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.ui.attachmentviewer.ViewerHeaderUi
import com.nyx.nyxchat.ui.attachmentviewer.ViewerLook
import com.nyx.nyxchat.ui.attachmentviewer.ViewerVideoUi
import com.nyx.nyxchat.ui.chat.AttachmentUi
import com.nyx.nyxchat.ui.chat.components.AttachmentImage
import com.nyx.nyxchat.ui.chat.components.toFraction
import com.nyx.nyxchat.ui.chat.formatPlaybackTime
import com.nyx.nyxchat.ui.components.InfoModal
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked

private val Sides = 80.dp
private val BarWidth = 420.dp
private val PictureCorner = 8.dp
private val ThumbShape = RoundedCornerShape(10.dp)
private val PillShape = RoundedCornerShape(26.dp)
private const val PILL_ALPHA = 0.7f
private const val ARROW_ALPHA = 0.08f
private const val TRACK_ALPHA = 0.3f
private const val THUMB_FILL_ALPHA = 0.1f
private val TitleStyle = TextStyle(fontFamily = BricolageGrotesque, fontWeight = FontWeight.Normal, fontSize = 18.sp, lineHeight = 22.sp)
private val MomentStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 18.sp)
private val TimeStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 20.sp, fontFeatureSettings = "tnum")

/** The viewer of a window. It covers the whole window, so its header stands beside the window buttons, [windowButtons] wide. */
internal fun windowViewerLook(windowButtons: Dp) = ViewerLook(
    sides = Sides,
    barWidth = BarWidth,
    corner = PictureCorner,
    header = { Header(it, windowButtons) },
    arrows = { page, count, onPage ->
        if (page > 0) {
            Arrow(NyxIcons.ChevronLeft, stringResource(R.string.attachment_album_page_previous), Modifier.align(Alignment.CenterStart)) { onPage(page - 1) }
        }
        if (page < count - 1) {
            Arrow(NyxIcons.ChevronRight, stringResource(R.string.attachment_album_page_next), Modifier.align(Alignment.CenterEnd)) { onPage(page + 1) }
        }
    },
    strip = { items, page, onPage -> Strip(items, page, onPage) },
    videoControls = { video, modifier -> VideoControls(video, modifier) },
    refused = { onDismiss ->
        InfoModal(
            isVisible = true,
            title = stringResource(R.string.desktop_view_once_title),
            message = stringResource(R.string.desktop_view_once_message),
            primaryButtonText = stringResource(R.string.verify_link_ok),
            onPrimaryClick = onDismiss,
            onDismiss = onDismiss,
        )
    },
)

@Composable
private fun Header(header: ViewerHeaderUi, windowButtons: Dp) {
    val colors = NyxTheme.colors
    var more by remember { mutableStateOf<LayoutCoordinates?>(null) }
    Row(
        modifier = Modifier.fillMaxWidth().height(64.dp).padding(start = windowButtons + 18.dp, end = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = header.title,
                style = TitleStyle.copy(letterSpacing = tracked((-0.5).sp)),
                color = colors.content,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            header.subtitle?.let { subtitle ->
                Text(
                    text = subtitle,
                    style = MomentStyle,
                    color = colors.contentSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { header.subtitleDescription?.let { contentDescription = it } },
                )
            }
        }
        header.onSave?.let { WindowIconButton(NyxIcons.Download, stringResource(R.string.attachment_viewer_save), it) }
        header.onForward?.let { WindowIconButton(NyxIcons.Send, stringResource(R.string.message_action_forward), it) }
        header.onMore?.let {
            WindowIconButton(NyxIcons.DotsVertical, stringResource(R.string.chat_more_options), it, Modifier.onGloballyPositioned { place -> more = place })
        }
        WindowIconButton(NyxIcons.X, stringResource(R.string.button_close), header.onClose)
    }
    header.menu?.let { WindowViewerMenu(it, more) }
}

@Composable
private fun Arrow(glyph: NyxGlyph, label: String, modifier: Modifier, onClick: () -> Unit) {
    WindowIconButton(
        icon = glyph,
        label = label,
        onClick = onClick,
        modifier = modifier.padding(horizontal = 20.dp).clip(CircleShape).background(NyxTheme.colors.content.copy(alpha = ARROW_ALPHA)),
        iconSize = 24.dp,
        size = 48.dp,
        corner = 24.dp,
    )
}

/** Every picture of the message, small, with a ring around the one on screen. */
@Composable
private fun Strip(items: List<AttachmentUi>, page: Int, onPage: (Int) -> Unit) {
    val colors = NyxTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .wrapContentWidth()
            .horizontalScroll(rememberScrollState())
            .padding(start = 20.dp, top = 14.dp, end = 20.dp, bottom = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEachIndexed { index, item ->
            val video = item.kind == AttachmentKind.VIDEO
            val label = stringResource(if (video) R.string.attachment_album_cell_video else R.string.attachment_album_cell_photo, index + 1, items.size)
            val chosen = index == page
            Box(
                modifier = Modifier
                    .size(width = 60.dp, height = 44.dp)
                    .clip(ThumbShape)
                    .background(colors.content.copy(alpha = THUMB_FILL_ALPHA))
                    .then(if (chosen) Modifier.border(2.dp, colors.content, ThumbShape) else Modifier)
                    .selectable(selected = chosen, role = Role.Tab) { onPage(index) }
                    .semantics { contentDescription = label },
                contentAlignment = Alignment.Center,
            ) {
                // A video's content is no picture: its thumbnail stands for it
                val picture = if (video) item.previewRef else item.contentRef ?: item.previewRef
                picture?.let { AttachmentImage(model = it, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                if (video) NyxIcon(glyph = NyxIcons.PlayerPlay, contentDescription = null, tint = colors.content, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun VideoControls(video: ViewerVideoUi, modifier: Modifier) {
    val colors = NyxTheme.colors
    val playing = video.playback?.isPlaying == true
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, bottom = 18.dp)
            .clip(PillShape)
            .background(colors.background.copy(alpha = PILL_ALPHA))
            // A click beside a control stays here and does not hide the header
            .pointerInput(Unit) { detectTapGestures {} }
            .padding(start = 6.dp, top = 4.dp, end = 6.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WindowIconButton(
            if (playing) NyxIcons.PlayerPause else NyxIcons.PlayerPlay,
            stringResource(if (playing) R.string.attachment_action_pause else R.string.attachment_action_play),
            video.onTogglePlayback,
        )
        Text(formatPlaybackTime(video.playback?.positionMs ?: 0L), style = TimeStyle, color = colors.content)
        Track(video.playback?.progress ?: 0f, video.onSeek, Modifier.weight(1f))
        Text(formatPlaybackTime(video.durationMs), style = TimeStyle, color = colors.content)
        WindowIconButton(
            if (video.muted) NyxIcons.VolumeOff else NyxIcons.Volume2,
            stringResource(if (video.muted) R.string.chat_menu_action_unmute else R.string.chat_menu_action_mute),
            video.onToggleMute,
            iconSize = 20.dp,
        )
    }
}

/** Where the video is; a click moves it there. */
@Composable
private fun Track(progress: Float, onSeek: (Float) -> Unit, modifier: Modifier) {
    val colors = NyxTheme.colors
    val label = stringResource(R.string.desktop_video_position)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Box(
        modifier = modifier
            .height(44.dp)
            .pointerInput(onSeek, rtl) { detectTapGestures { onSeek(it.x.toFraction(size.width, rtl)) } }
            .semantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f)
                setProgress {
                    onSeek(it.coerceIn(0f, 1f))
                    true
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val bar = Modifier.height(4.dp).clip(CircleShape)
        Box(bar.fillMaxWidth().background(colors.content.copy(alpha = TRACK_ALPHA)))
        Box(bar.fillMaxWidth(progress).background(colors.content))
        // The knob's middle stands where the bar ends, so it never leaves the track
        Row(Modifier.fillMaxWidth()) {
            if (progress > 0f) Box(Modifier.weight(progress))
            Box(Modifier.width(14.dp).height(14.dp).clip(CircleShape).background(colors.content))
            if (progress < 1f) Box(Modifier.weight(1f - progress))
        }
    }
}
