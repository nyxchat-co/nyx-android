package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.usecase.SendAttachmentsUseCase
import com.nyx.nyxchat.domain.chat.MentionDraft
import com.nyx.nyxchat.ui.chat.ChatVoice
import com.nyx.nyxchat.ui.chat.LocalDragOver
import com.nyx.nyxchat.ui.chat.LocalMediaPaste
import com.nyx.nyxchat.ui.chat.PendingAttachment
import com.nyx.nyxchat.ui.chat.RecordingUi
import com.nyx.nyxchat.ui.chat.SendUi
import com.nyx.nyxchat.ui.chat.components.MentionSuggestions
import com.nyx.nyxchat.ui.chat.components.SlideToCancelCue
import com.nyx.nyxchat.ui.chat.components.WaveformBars
import com.nyx.nyxchat.ui.chat.components.icon
import com.nyx.nyxchat.ui.chat.components.label
import com.nyx.nyxchat.ui.chat.composerKeys
import com.nyx.nyxchat.ui.chat.formatPlaybackTime
import com.nyx.nyxchat.ui.chat.isCaptionTooLong
import com.nyx.nyxchat.ui.chat.sharedContentOf
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.components.ModalFrame
import com.nyx.nyxchat.ui.components.WindowActions
import com.nyx.nyxchat.ui.components.WindowTitle
import com.nyx.nyxchat.ui.components.rememberModalHaze
import com.nyx.nyxchat.ui.components.sheetPanel
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.formatFileSize
import com.nyx.nyxchat.ui.platform.rememberDocumentPicker
import com.nyx.nyxchat.ui.platform.rememberPhotoPicker
import com.nyx.nyxchat.ui.settings.components.SettingsToggleRow
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import com.nyx.nyxchat.utils.rememberPlatformContext

private val PanelWidth = 528.dp
private val BarPitch = 6.dp
private val TileShape = RoundedCornerShape(8.dp)
private const val TILE_ALPHA = 0.08f
private const val REMOVE_ALPHA = 0.55f
private const val OFF_ALPHA = 0.5f
private val TileText = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 11.sp, lineHeight = 15.sp)
private val DropTitle = TextStyle(fontFamily = BricolageGrotesque, fontWeight = FontWeight.Normal, fontSize = 24.sp, lineHeight = 30.sp)
private val DropText = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 20.sp)
private val TimerText = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp, fontFeatureSettings = "tnum")

/**
 * What waits to be sent, before it is: the items, the caption and the choices, over the window. Nothing leaves until Send,
 * and Cancel drops every item. A pick is not drawn here: only the preparer decodes one, behind its limits.
 */
@Composable
internal fun WindowSendPanel(send: SendUi) {
    val state = send.state
    val items = state.pendingAttachments
    val cancel = { items.forEach(send.onRemove) }
    val pickPhotos = rememberPhotoPicker(SendAttachmentsUseCase.MAX_ITEMS, send.onPhotos)
    // Split by kind as a drop is, so a picture picked here is still prepared as a photo
    val pickDocuments = rememberDocumentPicker { uris ->
        val picked = sharedContentOf(uris)
        send.onPhotos(picked.media)
        send.onDocuments(picked.documents)
    }
    val media = items.any { it.kind == AttachmentKind.IMAGE || it.kind == AttachmentKind.VIDEO }
    // More of what is here already: photos go through the photo picker, which keeps them photos
    val add: (() -> Unit)? = when {
        state.viewOnce || items.size >= SendAttachmentsUseCase.MAX_ITEMS -> null
        media && state.offersPhotos -> {
            { pickPhotos(state.offersVideo) }
        }
        state.offersFiles -> pickDocuments
        else -> null
    }
    // Refused on Send otherwise, which a direct chat would learn only there
    val tooLong = state.isMessageOverLimit || isCaptionTooLong(send.field.text.toString().trim())
    val canSend = state.canSendDraft && state.canSendMessage && !tooLong
    ModalFrame(onDismiss = cancel, modifier = LocalMediaPaste.current, width = PanelWidth) {
        // The toggle rows pad themselves, so they get less and their text starts where the rest does
        val inset = Modifier.padding(horizontal = 24.dp)
        val rowInset = Modifier.padding(horizontal = 24.dp - Dimensions.settingsRowHorizontalPadding)
        Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val photos = items.all { it.kind == AttachmentKind.IMAGE && !it.sendAsFile }
            WindowTitle(pluralStringResource(if (photos) R.plurals.desktop_send_photos else R.plurals.desktop_send_items, items.size, items.size), inset)
            Row(Modifier.horizontalScroll(rememberScrollState()).then(inset), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items.forEach { Tile(it, onRemove = { send.onRemove(it) }) }
                if (add != null) AddTile(add)
            }
            Column(inset) { Caption(send, tooLong) }

            val choices = items.filter { state.offersSendAsFile && it.offersSendAsFile }
            if (choices.isNotEmpty()) {
                val asFile = choices.any { it.sendAsFile }
                // What joins the selection after the switch was turned on goes as a file too
                LaunchedEffect(asFile, choices.size) {
                    if (asFile) choices.filterNot { it.sendAsFile }.forEach { send.onSendAsFile(it, true) }
                }
                SettingsToggleRow(
                    label = stringResource(R.string.attachment_send_as_file),
                    checked = asFile,
                    onCheckedChange = { on -> choices.forEach { send.onSendAsFile(it, on) } },
                    onToggleLabel = stringResource(R.string.attachment_send_as_file),
                    toggleStateDescription = stringResource(if (asFile) R.string.attachment_send_as_file_state_on else R.string.attachment_send_as_file_state_off),
                    supportingText = stringResource(R.string.attachment_send_as_file_supporting),
                    modifier = rowInset,
                )
            }
            if (state.showsViewOnce) {
                SettingsToggleRow(
                    label = stringResource(R.string.view_once_toggle_label),
                    checked = state.viewOnce,
                    onCheckedChange = send.onViewOnce,
                    onToggleLabel = stringResource(R.string.view_once_toggle_label),
                    toggleStateDescription = stringResource(if (state.viewOnce) R.string.view_once_toggle_on else R.string.view_once_toggle_off),
                    supportingText = stringResource(R.string.view_once_toggle_supporting),
                    modifier = rowInset,
                )
            }
            WindowActions(inset) {
                send.onSchedule?.let { FlatButton(text = stringResource(R.string.schedule_send_action), onClick = it, size = ButtonSize.Window, enabled = !tooLong) }
                FlatButton(text = stringResource(R.string.button_cancel), onClick = cancel, size = ButtonSize.Window)
                GlassButton(
                    text = stringResource(R.string.attachment_whistle_warning_send),
                    onClick = send.onSend,
                    enabled = canSend,
                    size = ButtonSize.Window,
                    icon = null,
                )
            }
        }
    }
}

/** One item with its remove button. */
@Composable
private fun Tile(item: PendingAttachment, onRemove: () -> Unit) {
    val colors = NyxTheme.colors
    val name = item.label()
    Box(Modifier.size(width = 115.dp, height = 102.dp).clip(TileShape).background(colors.content.copy(alpha = TILE_ALPHA))) {
        Column(
            modifier = Modifier.fillMaxSize().padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        ) {
            NyxIcon(glyph = item.icon, contentDescription = null, tint = colors.content, modifier = Modifier.size(24.dp))
            Text(name, style = TileText, color = colors.content, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            item.size?.let { Text(formatFileSize(rememberPlatformContext(), it), style = TileText, color = colors.contentSecondary, maxLines = 1) }
        }
        WindowIconButton(
            icon = NyxIcons.X,
            label = stringResource(R.string.content_desc_attachment_remove, name),
            onClick = onRemove,
            modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).clip(CircleShape).background(colors.background.copy(alpha = REMOVE_ALPHA)),
            iconSize = 14.dp,
            size = 24.dp,
            corner = 12.dp,
        )
    }
}

@Composable
private fun AddTile(onAdd: () -> Unit) {
    val colors = NyxTheme.colors
    val label = stringResource(R.string.attachment_sheet_title)
    Box(
        modifier = Modifier
            .size(width = 115.dp, height = 102.dp)
            .clip(TileShape)
            .background(colors.content.copy(alpha = TILE_ALPHA))
            .clickable(role = Role.Button, onClickLabel = label, onClick = onAdd),
        contentAlignment = Alignment.Center,
    ) {
        NyxIcon(glyph = NyxIcons.Plus, contentDescription = label, tint = colors.content, modifier = Modifier.size(20.dp))
    }
}

/** The composer's own field, so what was typed comes along, with the composer's keys. */
@Composable
private fun Caption(send: SendUi, tooLong: Boolean) {
    val state = send.state
    val field = send.field
    // A view-once item takes no caption. One that is there already can still be taken out
    val takesText = !state.viewOnce || field.text.isNotEmpty()
    GlassTextField(
        state = field,
        label = stringResource(R.string.attachment_caption_placeholder),
        modifier = Modifier.alpha(if (takesText) 1f else OFF_ALPHA),
        fieldModifier = Modifier.composerKeys(field, canSend = state.canSendDraft && state.canSendMessage && !tooLong, onSend = send.onSend, onEditLast = {}),
        isError = tooLong,
        supportingText = when {
            !tooLong -> null
            state.isMessageOverLimit -> state.messageLimit?.let { stringResource(R.string.whistles_thread_error_too_long, it) }
            else -> stringResource(R.string.error_message_too_long)
        },
        enabled = takesText,
        multiLine = true,
        minLines = 1,
        maxLines = 4,
    )

    // The members an `@` in the caption offers, as under the composer
    val picked = remember { mutableStateListOf<String>() }
    val query = if (state.mentionCandidates.isNotEmpty() && field.selection.collapsed) MentionDraft.queryAt(field.text, field.selection.start, picked) else null
    val matches = query?.let { MentionDraft.matching(state.mentionCandidates, it.text) }.orEmpty()
    if (query != null && matches.isNotEmpty()) {
        MentionSuggestions(
            members = matches,
            onPick = { member ->
                val inserted = "@${member.name} "
                field.edit {
                    replace(query.start, selection.start, inserted)
                    placeCursorBeforeCharAt(query.start + inserted.length)
                }
                picked += member.name
                send.onMentionPicked(member.groupDid, member.name)
            },
        )
    }
}

/** Over the window while files are dragged over it: where they would go. */
@Composable
internal fun WindowDropHint(chat: String) {
    val over by LocalDragOver.current.collectAsState()
    if (!over) return
    // The window blurs behind this as it does behind a modal
    rememberModalHaze(null)
    val colors = NyxTheme.colors
    Popup {
        Box(Modifier.fillMaxSize().background(colors.scrim), contentAlignment = Alignment.Center) {
            Column(
                modifier = Modifier.padding(24.dp).sheetPanel(RoundedCornerShape(20.dp)).padding(horizontal = 56.dp, vertical = 40.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NyxIcon(glyph = NyxIcons.Photo, contentDescription = null, tint = colors.content, modifier = Modifier.padding(bottom = 8.dp).size(32.dp))
                Text(stringResource(R.string.desktop_drop_title, chat), style = DropTitle.copy(letterSpacing = tracked((-1.2).sp)), color = colors.content, textAlign = TextAlign.Center)
                Text(stringResource(R.string.desktop_drop_note), style = DropText, color = colors.contentSecondary, textAlign = TextAlign.Center)
            }
        }
    }
}

/** A recording in the composer: delete it, its length, how loud it has been and, while the mic is held, the cue that a slide cancels it. */
@Composable
internal fun RowScope.WindowRecording(recording: RecordingUi) {
    val colors = NyxTheme.colors
    WindowIconButton(NyxIcons.Trash, stringResource(R.string.attachment_voice_record_cancel), recording.onDiscard, iconSize = 20.dp, corner = 22.dp)
    Box(Modifier.size(10.dp).clip(CircleShape).background(colors.errorText))
    // Said as the phone's locked bar says it: the recording goes on by itself
    val lockedState = stringResource(R.string.attachment_voice_locked)
    Text(formatPlaybackTime(recording.elapsedMs), Modifier.semantics { if (recording.locked) stateDescription = lockedState }, style = TimerText, color = colors.content)
    BoxWithConstraints(Modifier.weight(1f).padding(vertical = 10.dp)) {
        // As many bars as fit, the newest of the recording; what is still to come stands faded, so they fill as it goes
        val bars = (maxWidth / BarPitch).toInt().coerceIn(1, ChatVoice.VOICE_LEVEL_BARS)
        val shown = recording.levels.takeLast(bars)
        WaveformBars(levels = shown + List(bars - shown.size) { 0 }, progress = shown.size.toFloat() / bars, onBubble = colors.content)
    }
    if (!recording.locked) SlideToCancelCue(recording.slide)
}
