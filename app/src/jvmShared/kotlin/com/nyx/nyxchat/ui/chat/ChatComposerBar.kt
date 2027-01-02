package com.nyx.nyxchat.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendAvailability
import com.nyx.nyxchat.domain.chat.MentionDraft
import com.nyx.nyxchat.domain.chat.TextFormatting
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.model.ReplyTo
import com.nyx.nyxchat.ui.NyxTestTags
import com.nyx.nyxchat.ui.chat.components.AttachButton
import com.nyx.nyxchat.ui.chat.components.AttachmentDefaults
import com.nyx.nyxchat.ui.chat.components.AttachmentSelectionStrip
import com.nyx.nyxchat.ui.chat.components.ComposerLinkPreview
import com.nyx.nyxchat.ui.chat.components.EditBar
import com.nyx.nyxchat.ui.chat.components.MentionSuggestions
import com.nyx.nyxchat.ui.chat.components.RecordingStrip
import com.nyx.nyxchat.ui.chat.components.RecordingUi
import com.nyx.nyxchat.ui.chat.components.ReplyBar
import com.nyx.nyxchat.ui.chat.components.VoiceRecordButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.NoPersonalizedLearning
import com.nyx.nyxchat.ui.components.glassFill
import com.nyx.nyxchat.ui.components.rememberMotionReduced
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.MaskInk
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.chatTextSize
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Send and the mic take each other's place from a hundredth of their size, never from nothing: Compose keeps a layer
 * that was hit-tested at scale zero as one no pointer reaches, also once it has grown, and the mouse rests right there.
 */
private const val SLOT_SCALE = 0.01f
private val SlotEnter = fadeIn() + scaleIn(initialScale = SLOT_SCALE)
private val SlotExit = fadeOut() + scaleOut(targetScale = SLOT_SCALE)

private val NoVoiceMeter: StateFlow<VoiceMeter> = MutableStateFlow(VoiceMeter())

/** The strip in a scope of its own: each sample of [meter] recomposes it and not the composer. */
@Composable
private fun LiveRecordingStrip(meter: StateFlow<VoiceMeter>, locked: Boolean, slide: Float, onDiscard: () -> Unit, modifier: Modifier) {
    val now by meter.collectAsState()
    RecordingStrip(RecordingUi(now.elapsedMs, now.levels, locked, slide, onDiscard), modifier)
}

/**
 * Message input section at the bottom.
 *
 * @param canSendDraft whether the draft has anything to send and fits [characterLimit]; the send
 *   button appears only then.
 * @param onImagesReceived an image pasted into the field or inserted by the keyboard, read off the main thread while the sender's grant lives: it enters the attachment strip as a picked photo does. Null where the field takes none (edit mode); the field also takes none while attaching is unavailable.
 * @param characterLimit the whistle thread limit, or null for chats without one. A whistle
 *   composer shows no counter, only the reason once a draft passes the limit.
 * @param isOverLimit the draft is longer than [characterLimit]; the reason shows under the field.
 * @param showTooLong Send was pressed on a draft over the limit; says why nothing left.
 * @param onFooterHeightChange the height in pixels the too-long footer adds to the composer.
 * @param enabled false for a whistle that is waiting to be accepted. The field stops taking input
 *   and the send button never appears; the banner above the list is what says why, so the composer
 *   does not repeat it. A closed whistle never gets here: it has no composer
 *   ([ChatUiState.showsComposer]). Neither does a conversation whose row has not loaded yet, or
 *   that no longer exists.
 * @param isWhistle asks the keyboard to keep this field out of its personalised learning and not
 *   to autocorrect it, always. Both are requests a keyboard may ignore — see the comment where the
 *   field is wrapped in [NoPersonalizedLearning].
 * @param incognitoKeyboard the user's "Incognito keyboard" setting: a direct or group chat asks the
 *   keyboard for the same two things as a whistle does. Off, they keep the keyboard's default
 *   behaviour, suggestions and learning included.
 * @param attachAvailability whether the "+" attach control is shown, and enabled, at the start of
 *   the field (docs/protocols/attachments.md, "On the device"); in a whistle thread, shown only while its record takes
 *   photos or documents.
 * @param isAddingAttachments picks are being read for their kind; the control shows a spinner.
 * @param onAttachClick the attach control, enabled or not; the ViewModel opens the sheet.
 * @param pendingAttachments what the composer holds to send; the strip above the field, and the
 *   field becomes their caption.
 * @param onRemoveAttachment a chip's remove button.
 * @param onSendAsFileChange "Send as file" on a picked photo's chip (docs/protocols/attachments.md, "On the device").
 * @param onEditAttachment the edit button on a photo's chip, which opens the media editor.
 * @param viewOnceOffered whether the "View once" switch shows: the selection can be sent view-once, or the switch is on.
 * @param viewOnce the "View once" switch. While it is on the field and the attach control take nothing: such a message has no caption and one item. Text already in the field can still be taken out.
 * @param onViewOnceChange the switch was flipped.
 * @param offersSendAsFile whether a picked photo's chip offers "Send as file"; never in a whistle
 *   thread.
 * @param onExtrasHeightChange the height in pixels the reply bar, the strip and the hint add to the composer.
 * @param replyingTo the message the next text replies to; its bar shows above the field, on the same glass.
 * @param replyAuthor who sent [replyingTo], already resolved ("You" for our own).
 * @param onCancelReply the reply bar's X.
 * @param mentionCandidates the members an `@` typed in the field offers, in a group; empty where there is nobody to mention.
 * @param onMentionPicked a member was picked from that list: its `@Name` is already in the field.
 * @param editingOriginal the text of the message being edited, or null while the composer writes a new one; its bar takes the reply bar's place.
 * @param onCancelEdit the edit bar's X, which leaves edit mode.
 * @param linkPreviewDraft the preview of the draft's first link, loading or ready, shown above the field; null for none.
 * @param onDismissLinkPreview the preview's X.
 * @param pendingVoiceNote the recorded voice note the composer holds, alone, as the strip's chip;
 *   the field becomes its caption.
 * @param onRemoveVoiceNote the voice note chip's remove button.
 * @param voiceNotePlayback where the held voice note stands while it is open in the chat's player, read lazily so each tick of its position recomposes only the player.
 * @param onVoiceNotePlay the held voice note's play or pause; null leaves its chip a label only.
 * @param onVoiceNoteSeek a tap or drag on the held voice note's track, as a fraction of its length.
 * @param onVoiceSpeedCycle a tap on the held voice note's speed chip.
 * @param voiceNoteWarning the warning under the held voice note's chip, "Your voice can identify
 *   you" in a whistle thread; null elsewhere.
 * @param showsVoiceRecorder the hold-to-record mic stands where Send does (docs/protocols/attachments.md, "On the device"):
 *   the draft is empty with nothing selected and the conversation takes a voice note.
 * @param recorderStarted a recording is under way, which the strip shows over the field once the
 *   press has lasted.
 * @param voiceCapture how the recording is held; locked, the strip gains its bin and Send takes
 *   the mic's place.
 * @param voiceMeter the recording's time and levels, which the strip alone reads.
 * @param onEditLast Up in an empty field on the desktop: the user's last message opens for editing.
 * @param onScheduleClick a long press on Send: the draft's time is picked and it is sent then; null where the chat takes no scheduled message, and Send has no long press.
 * @param onVoicePress the mic was pressed: the caller checks the microphone grant and starts.
 * @param onVoiceCancel the held mic was slid towards the start edge, or the locked strip's bin was pressed: the note is discarded.
 * @param onVoiceLock the held mic was slid up: the recording goes on without the finger.
 * @param onVoiceRelease the mic was let go: the note is kept.
 * @param onVoiceSend Send of a locked recording: the note is stopped and sent.
 * @param showVoiceHoldHint the mic was only tapped: "Hold to record" sweeps in over the "+" and the placeholder.
 * @param microphoneRefusal the microphone was refused: why it is needed shows under the field,
 *   with [onAllowMicrophone] to ask again, or to open Nyx's settings when Android no longer asks.
 * @param focusRequest raised by one each time the field is to take focus and open the keyboard from outside, as the voice warning's "Write instead" does.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MessageInputSection(
    fieldState: TextFieldState,
    onImagesReceived: ((() -> List<ReceivedImage?>) -> Unit)?,
    onSendMessage: () -> Unit,
    onEditLast: () -> Unit,
    onScheduleClick: (() -> Unit)?,
    canSendDraft: Boolean,
    characterLimit: Int?,
    isOverLimit: Boolean,
    showTooLong: Boolean,
    onFooterHeightChange: (Int) -> Unit,
    enabled: Boolean = true,
    isWhistle: Boolean = false,
    incognitoKeyboard: Boolean = false,
    attachAvailability: AttachmentSendAvailability = AttachmentSendAvailability.Hidden,
    isAddingAttachments: Boolean = false,
    onAttachClick: () -> Unit = {},
    pendingAttachments: List<PendingAttachment> = emptyList(),
    onRemoveAttachment: (PendingAttachment) -> Unit = {},
    onSendAsFileChange: (PendingAttachment, Boolean) -> Unit = { _, _ -> },
    onEditAttachment: ((PendingAttachment) -> Unit)? = null,
    offersSendAsFile: Boolean = true,
    viewOnceOffered: Boolean = false,
    viewOnce: Boolean = false,
    onViewOnceChange: (Boolean) -> Unit = {},
    onExtrasHeightChange: (Int) -> Unit = {},
    replyingTo: ReplyTo? = null,
    replyAuthor: String = "",
    onCancelReply: () -> Unit = {},
    mentionCandidates: List<GroupMember> = emptyList(),
    onMentionPicked: (did: String, name: String) -> Unit = { _, _ -> },
    editingOriginal: String? = null,
    onCancelEdit: () -> Unit = {},
    linkPreviewDraft: LinkPreviewDraft? = null,
    onDismissLinkPreview: () -> Unit = {},
    pendingVoiceNote: PendingVoiceNote? = null,
    onRemoveVoiceNote: () -> Unit = {},
    voiceNotePlayback: () -> PlaybackUi? = { null },
    onVoiceNotePlay: (() -> Unit)? = null,
    onVoiceNoteSeek: (Float) -> Unit = {},
    onVoiceSpeedCycle: () -> Unit = {},
    voiceNoteWarning: String? = null,
    showsVoiceRecorder: Boolean = false,
    recorderStarted: Boolean = false,
    voiceCapture: VoiceCapture = VoiceCapture.IDLE,
    voiceMeter: StateFlow<VoiceMeter> = NoVoiceMeter,
    onVoicePress: () -> Unit = {},
    onVoiceRelease: () -> Unit = {},
    onVoiceCancel: () -> Unit = {},
    onVoiceLock: () -> Unit = {},
    onVoiceSend: () -> Unit = {},
    showVoiceHoldHint: Boolean = false,
    microphoneRefusal: MicrophoneRefusal? = null,
    onAllowMicrophone: () -> Unit = {},
    focusRequest: Int = 0,
) {
    val fieldFocus = remember { FocusRequester() }
    val isEmpty = fieldState.text.isEmpty()
    // An edit writes a text only, whatever the composer holds to send
    val holdsViewOnce = viewOnce && editingOriginal == null
    // Read only and not disabled, so the field keeps the focus that sends with Enter on the desktop
    val fieldReadOnly = holdsViewOnce && isEmpty
    val takesImages = onImagesReceived != null && enabled && !holdsViewOnce && attachAvailability is AttachmentSendAvailability.Available
    val keyboard = LocalSoftwareKeyboardController.current
    val focusField = {
        fieldFocus.requestFocus()
        keyboard?.show()
    }
    LaunchedEffect(focusRequest) {
        if (focusRequest > 0) focusField()
    }
    val showsAttach = attachAvailability !is AttachmentSendAvailability.Hidden
    val hasAttachments = pendingAttachments.isNotEmpty() || pendingVoiceNote != null
    val voiceLocked = voiceCapture == VoiceCapture.LOCKED
    // The recorder starts on press, but the strip shows a recording only once the press has lasted
    // as long as a long press: a tap shows the hint alone
    val holdTimeoutMs = LocalViewConfiguration.current.longPressTimeoutMillis
    var holdConfirmed by remember { mutableStateOf(false) }
    LaunchedEffect(recorderStarted) {
        holdConfirmed = false
        if (recorderStarted) {
            // Undo passes the input transformation by: it would put earlier text back under the strip, and send it as the note's caption
            fieldState.undoState.clearHistory()
            delay(holdTimeoutMs)
            holdConfirmed = true
        }
    }
    val isRecording = recorderStarted && (holdConfirmed || voiceLocked)
    // The field under the strip takes nothing typed: nobody would see it
    val covered by rememberUpdatedState(recorderStarted)
    val takesNothingCovered = remember { InputTransformation { if (covered) revertAllChanges() } }
    // How far the held mic has been slid towards cancelling, for the strip's cue
    var voiceSlide by remember { mutableFloatStateOf(0f) }
    val reducedMotion = rememberMotionReduced()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    // Typing hides the hint: the field it covers takes the text
    val holdHint = animateFloatAsState(
        targetValue = if (showVoiceHoldHint && isEmpty) 1f else 0f,
        animationSpec = tween(if (reducedMotion) HOLD_HINT_FADE_MS else HOLD_HINT_SWEEP_MS),
        label = "voiceHoldHint",
    )
    val holdHintShown by remember { derivedStateOf { holdHint.value > 0f } }
    // One line under the field: why the mic is needed
    val voiceHint = microphoneRefusal?.let { stringResource(R.string.attachment_voice_permission_message) }
    val hintShown = voiceHint != null

    // Measured outside their padding, so the gaps around them count too
    var stripHeightPx by remember { mutableIntStateOf(0) }
    var hintHeightPx by remember { mutableIntStateOf(0) }
    var replyBarHeightPx by remember { mutableIntStateOf(0) }
    var linkPreviewHeightPx by remember { mutableIntStateOf(0) }
    var mentionHeightPx by remember { mutableIntStateOf(0) }
    val hasReply = replyingTo != null || editingOriginal != null
    val hasLinkPreview = linkPreviewDraft != null
    // The `@` the cursor is in the word of; its list shows while a member of the group fits it
    val pickedNames = remember { mutableStateListOf<String>() }
    val mentionQuery = if (mentionCandidates.isNotEmpty() && enabled && fieldState.selection.collapsed) {
        MentionDraft.queryAt(fieldState.text, fieldState.selection.start, pickedNames)
    } else {
        null
    }
    val mentionMatches = mentionQuery?.let { MentionDraft.matching(mentionCandidates, it.text) }
    // With nothing typed after the `@` every member fits; with a word typed and nobody fitting, the list says so.
    // Past a space the text is most likely a sentence, so the list shows only while somebody still fits.
    val hasMentionList = mentionQuery != null &&
        (mentionMatches.orEmpty().isNotEmpty() || (mentionQuery.text.isNotEmpty() && mentionQuery.text.none { it.isWhitespace() }))
    LaunchedEffect(hasAttachments, stripHeightPx, hintShown, hintHeightPx, hasReply, replyBarHeightPx, hasLinkPreview, linkPreviewHeightPx, hasMentionList, mentionHeightPx) {
        onExtrasHeightChange(
            (if (hasAttachments) stripHeightPx else 0) +
                (if (hintShown) hintHeightPx else 0) +
                (if (hasReply) replyBarHeightPx else 0) +
                (if (hasLinkPreview) linkPreviewHeightPx else 0) +
                (if (hasMentionList) mentionHeightPx else 0),
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(LocalChatLook.current.composerPadding),
    ) {
        // The message the text will reply to, on the same glass as the field and measured with its
        // bottom gap, so the newest bubble stays clear of it
        if (editingOriginal != null) {
            EditBar(
                original = editingOriginal,
                onCancel = onCancelEdit,
                modifier = Modifier
                    .onSizeChanged { size -> replyBarHeightPx = size.height }
                    .padding(bottom = Dimensions.spacingSmall)
                    .composerFill(RoundedCornerShape(Dimensions.cornerRadiusXLarge)),
            )
        } else if (replyingTo != null) {
            ReplyBar(
                replyTo = replyingTo,
                author = replyAuthor,
                onCancel = onCancelReply,
                modifier = Modifier
                    .onSizeChanged { size -> replyBarHeightPx = size.height }
                    .padding(bottom = Dimensions.spacingSmall)
                    .composerFill(RoundedCornerShape(Dimensions.cornerRadiusXLarge)),
            )
        }

        // The preview of the draft's first link, on the same glass as the field and measured with its
        // bottom gap like the reply bar, so the newest bubble stays clear of it
        if (linkPreviewDraft != null) {
            val ready = linkPreviewDraft as? LinkPreviewDraft.Ready
            ComposerLinkPreview(
                host = LinkDetector.hostOf(linkPreviewDraft.url),
                title = ready?.preview?.title,
                description = ready?.preview?.description,
                onDismiss = onDismissLinkPreview,
                modifier = Modifier
                    .onSizeChanged { size -> linkPreviewHeightPx = size.height }
                    .padding(bottom = Dimensions.spacingSmall)
                    .composerFill(RoundedCornerShape(Dimensions.cornerRadiusXLarge)),
            )
        }

        // What is about to be sent, on the same glass as the field, with "Send as file" for the
        // picked photo whose chip is tapped (docs/protocols/attachments.md, "On the device")
        if (hasAttachments) {
            AttachmentSelectionStrip(
                items = pendingAttachments,
                onRemove = onRemoveAttachment,
                onSendAsFileChange = onSendAsFileChange,
                onEdit = onEditAttachment,
                voiceNote = pendingVoiceNote,
                onRemoveVoiceNote = onRemoveVoiceNote,
                voicePlayback = voiceNotePlayback,
                onVoicePlay = onVoiceNotePlay,
                onVoiceSeek = onVoiceNoteSeek,
                onVoiceSpeedCycle = onVoiceSpeedCycle,
                offersSendAsFile = offersSendAsFile,
                viewOnceOffered = viewOnceOffered,
                viewOnce = viewOnce,
                onViewOnceChange = onViewOnceChange,
                warning = voiceNoteWarning.takeIf { pendingVoiceNote != null },
                // A voice note is a chip and a line, each on its own glass; one balloon around
                // both would be a tall pill, so only the picks share a surface. Glass in every look: the messages pass under it
                surface = { chip, shape -> chip.glassFill(shape) },
                modifier = Modifier
                    .onSizeChanged { size -> stripHeightPx = size.height }
                    .padding(bottom = Dimensions.spacingSmall)
                    .then(
                        if (pendingVoiceNote == null) {
                            Modifier
                                .composerFill(RoundedCornerShape(Dimensions.cornerRadiusXLarge))
                                .padding(vertical = Dimensions.spacingSmall)
                        } else {
                            Modifier
                        },
                    ),
            )
        }

        // The members the `@` in the field offers, on the same glass, measured with its bottom gap like the bars above
        if (hasMentionList) {
            MentionSuggestions(
                members = mentionMatches.orEmpty(),
                onPick = { member ->
                    val end = fieldState.selection.start
                    val inserted = "@${member.name} "
                    fieldState.edit {
                        replace(mentionQuery.start, end, inserted)
                        placeCursorBeforeCharAt(mentionQuery.start + inserted.length)
                    }
                    pickedNames += member.name
                    onMentionPicked(member.groupDid, member.name)
                },
                modifier = Modifier
                    .onSizeChanged { size -> mentionHeightPx = size.height }
                    .padding(bottom = Dimensions.spacingSmall)
                    .composerFill(RoundedCornerShape(Dimensions.cornerRadiusXLarge)),
            )
        }

        // Bottom, so the send slot stays level with the last line when the field grows
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .composerFill(ComposerGlassShape),
            ) {
                // Always in a whistle, in a direct or group chat when the user turned on "Incognito
                // keyboard", and two requests to the keyboard. NoPersonalizedLearning sets
                // `EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING`, which keeps the text out of the
                // keyboard's dictionary and history (Gboard honours it). `autoCorrectEnabled = false`
                // leaves `InputType.TYPE_TEXT_FLAG_AUTO_CORRECT` off, a weaker hint some keyboards
                // read instead. Neither is a guarantee. The wrapper stays in place for every chat and
                // passes input through untouched when `enabled` is false, so the field keeps its state.
                val asksIncognito = ComposerKeyboard.asksIncognito(isWhistle, incognitoKeyboard)
                NoPersonalizedLearning(enabled = asksIncognito) {
                    // What a 48dp control leaves to be padded around its 24dp glyph, so the glyph stands 14dp off
                    val attachInset = Dimensions.composerAttachInset - (Dimensions.minTouchTarget - Dimensions.iconSizeMedium) / 2
                    Row(
                        modifier = Modifier
                            .graphicsLayer { alpha = 1f - holdHint.value }
                            // The pill stays as tall as the send button beside it, so the composer
                            // holds its height when that button fades in and out. The minimum
                            // counts the field's padding, so a one-line draft sits centred in 48dp.
                            .heightIn(min = Dimensions.minTouchTarget)
                            .padding(
                                // The 24dp "+" attach control sits 14dp from the pill's start edge
                                // (docs/protocols/attachments.md, "On the device") and the text 14dp from it. The control is
                                // a 48dp target around that glyph, so the pill pads only what the target does not; without
                                // the control the text input starts at a text field's usual inset.
                                // A locked recording begins with a button at the field's edge, as the "+" does
                                start = if ((showsAttach && !isRecording) || voiceLocked) {
                                    attachInset
                                } else {
                                    Dimensions.paddingMedium
                                },
                                end = 14.dp,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(if (showsAttach && !isRecording) attachInset else 10.dp),
                    ) {
                        if (showsAttach && !isRecording) {
                            AttachButton(
                                enabled = enabled && !holdsViewOnce && attachAvailability is AttachmentSendAvailability.Available,
                                onClick = onAttachClick,
                                modifier = LocalChatLook.current.attachButton,
                                busy = isAddingAttachments,
                            )
                        }

                        // The field stays under the recording strip: taken out, it would drop the keyboard
                        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            val formatEntries = listOf(
                                TextFormatting.Style.Bold to stringResource(R.string.format_bold),
                                TextFormatting.Style.Italic to stringResource(R.string.format_italic),
                                TextFormatting.Style.Strike to stringResource(R.string.format_strikethrough),
                                TextFormatting.Style.Mono to stringResource(R.string.format_monospace),
                            )
                            BasicTextField(
                                state = fieldState,
                                enabled = enabled,
                                readOnly = fieldReadOnly,
                                inputTransformation = takesNothingCovered,
                                keyboardOptions = ComposerKeyboard.keyboardOptions(asksIncognito),
                                textStyle = TextStyle(
                                    fontFamily = Inter,
                                    fontWeight = FontWeight.Light,
                                    fontSize = chatTextSize(),
                                    color = if (isEmpty) NyxTheme.colors.contentHint else NyxTheme.colors.content,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .graphicsLayer { alpha = if (isRecording) 0f else 1f }
                                    .semantics { if (isRecording) hideFromAccessibility() }
                                    .padding(vertical = 12.dp)
                                    .focusRequester(fieldFocus)
                                    .composerKeys(
                                        fieldState,
                                        canSend = enabled && canSendDraft,
                                        onSend = onSendMessage,
                                        onEditLast = { if (!recorderStarted) onEditLast() },
                                        takesText = !fieldReadOnly && !recorderStarted,
                                    )
                                    // A keyboard that stays up can still hand over an image, which a recording takes none of
                                    .then(if (takesImages) Modifier.receivesImages { read -> if (!recorderStarted) onImagesReceived(read) } else Modifier)
                                    .appendTextContextMenuComponents {
                                        if (fieldState.selection.collapsed) return@appendTextContextMenuComponents
                                        separator()
                                        formatEntries.forEach { (style, label) ->
                                            item(key = style, label = label) {
                                                fieldState.wrapSelection(style.marker)
                                                close()
                                            }
                                        }
                                        separator()
                                    },
                                cursorBrush = androidx.compose.ui.graphics.SolidColor(NyxTheme.colors.content),
                                decorator = { innerTextField ->
                                    Box(
                                        contentAlignment = Alignment.CenterStart, // Center vertically
                                    ) {
                                        // Under the strip the field is one empty line, whatever the text size
                                        if (isEmpty && !isRecording) {
                                            // With items pending the field is their caption
                                            Text(
                                                text = stringResource(
                                                    if (hasAttachments) R.string.attachment_caption_placeholder else R.string.chat_message_placeholder,
                                                ),
                                                fontFamily = Inter,
                                                fontWeight = FontWeight.Light,
                                                fontSize = chatTextSize(),
                                                color = NyxTheme.colors.contentHint,
                                            )
                                        }
                                        innerTextField()
                                    }
                                },
                            )

                            if (isRecording) {
                                LiveRecordingStrip(
                                    voiceMeter,
                                    voiceLocked,
                                    voiceSlide,
                                    onVoiceCancel,
                                    // Over the field, which a touch here must not reach
                                    Modifier.fillMaxWidth().pointerInput(Unit) {},
                                )
                            }
                        }
                    }
                }

                if (holdHintShown) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .padding(
                                start = if (showsAttach) Dimensions.composerAttachInset else Dimensions.paddingMedium,
                                end = 14.dp,
                            ),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            text = stringResource(R.string.attachment_voice_hold_hint),
                            fontFamily = Inter,
                            fontWeight = FontWeight.Light,
                            fontSize = chatTextSize(),
                            color = NyxTheme.colors.contentHint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .graphicsLayer {
                                    compositingStrategy = CompositingStrategy.Offscreen
                                    if (reducedMotion) alpha = holdHint.value
                                }
                                .drawWithContent {
                                    drawContent()
                                    if (!reducedMotion) {
                                        val soft = size.width / 2
                                        val edge = holdHint.value * (size.width + soft)
                                        drawRect(
                                            brush = Brush.horizontalGradient(
                                                colors = listOf(MaskInk, Color.Transparent),
                                                startX = if (rtl) size.width - edge + soft else edge - soft,
                                                endX = if (rtl) size.width - edge else edge,
                                            ),
                                            blendMode = BlendMode.DstIn,
                                        )
                                    }
                                }
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            }

            // Send and the mic share one slot, so the row keeps one gap whichever shows: Send once
            // the draft has something to send and fits the limit, the hold-to-record mic while it
            // has nothing (docs/protocols/attachments.md, "On the device")
            Box(contentAlignment = Alignment.Center) {
                androidx.compose.animation.AnimatedVisibility(
                    visible = enabled && canSendDraft,
                    enter = SlotEnter,
                    exit = SlotExit,
                ) {
                    GlassButton(
                        text = "",
                        onClick = onSendMessage,
                        isRound = true,
                        icon = if (editingOriginal != null && LocalChatLook.current.checkedEdit) NyxIcons.Check else NyxIcons.Send,
                        contentDescription = stringResource(R.string.content_desc_send_message),
                        onLongClick = onScheduleClick,
                        onLongClickLabel = stringResource(R.string.schedule_send_action),
                        modifier = Modifier.testTag(NyxTestTags.SEND_MESSAGE_FAB),
                        size = ButtonSize.Small,
                    )
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = enabled && voiceLocked,
                    enter = SlotEnter,
                    exit = SlotExit,
                ) {
                    GlassButton(
                        text = "",
                        onClick = onVoiceSend,
                        isRound = true,
                        icon = NyxIcons.Send,
                        contentDescription = stringResource(R.string.attachment_voice_send),
                        size = ButtonSize.Small,
                    )
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = enabled && showsVoiceRecorder && !canSendDraft && !voiceLocked,
                    enter = SlotEnter,
                    exit = SlotExit,
                ) {
                    VoiceRecordButton(
                        recording = isRecording,
                        onPress = onVoicePress,
                        onRelease = onVoiceRelease,
                        onCancel = onVoiceCancel,
                        onSlide = { voiceSlide = it },
                        onLock = onVoiceLock,
                    )
                }
            }
        }

        // No running counter: the reason shows only once a whistle draft passes the limit
        if (characterLimit != null && (isOverLimit || showTooLong)) {
            ComposerLimitFooter(
                characterLimit = characterLimit,
                onHeightChange = onFooterHeightChange,
            )
        } else {
            LaunchedEffect(Unit) { onFooterHeightChange(0) }
        }

        // The mic's: why the microphone is needed, with a way to ask again
        if (voiceHint != null) {
            ComposerHintFooter(
                text = voiceHint,
                onHeightChange = { hintHeightPx = it },
                actionLabel = when (microphoneRefusal) {
                    MicrophoneRefusal.ASK_AGAIN -> stringResource(R.string.attachment_voice_permission_allow)
                    MicrophoneRefusal.OPEN_SETTINGS -> stringResource(R.string.attachment_voice_permission_settings)
                    null -> null
                },
                onAction = onAllowMicrophone,
            )
        }
    }
}

/**
 * A line of explanation under the composer, on the field's glass: the reason a disabled attach
 * control gives when tapped, or why the microphone is needed, with [actionLabel] to ask for it again.
 * Measured like [ComposerLimitFooter], so the message list keeps its newest bubble clear of it.
 */
@Composable
private fun ComposerHintFooter(
    text: String,
    onHeightChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: () -> Unit = {},
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .onSizeChanged { size -> onHeightChange(size.height) }
            .padding(top = Dimensions.spacingSmall),
    ) {
        Column(
            modifier = Modifier
                .composerFill(ComposerGlassShape)
                .padding(horizontal = Dimensions.paddingMedium, vertical = Dimensions.paddingSmall),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = AttachmentDefaults.SUPPORTING_ALPHA),
                // Raised by a tap that moves focus nowhere, so the reason is spoken as it appears
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (actionLabel != null) {
                Box(
                    modifier = Modifier
                        .heightIn(min = Dimensions.minTouchTarget)
                        .clickable(role = Role.Button, onClick = onAction),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                }
            }
        }
    }
}

/**
 * The reason a whistle draft over the limit cannot leave (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"), shown only
 * while it is over. The message list scrolls behind the composer, so the text sits on the field's
 * glass ([composerFill]) rather than straight on whatever bubble passes underneath. [onHeightChange] reports the height this footer adds to the
 * composer, the gap above it included, so the message list keeps its newest bubble clear of it.
 */
@Composable
private fun ComposerLimitFooter(
    characterLimit: Int,
    onHeightChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            // Measured outside the top padding, so the gap under the field counts too.
            .onSizeChanged { size -> onHeightChange(size.height) }
            .padding(top = Dimensions.spacingSmall),
        horizontalAlignment = Alignment.End,
    ) {
        Column(
            modifier = Modifier
                .composerFill(ComposerGlassShape)
                .padding(horizontal = Dimensions.paddingMedium, vertical = Dimensions.paddingSmall),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
        ) {
            Text(
                text = stringResource(R.string.whistles_thread_error_too_long, characterLimit),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                // Appears while typing or on Send, neither of which moves focus to it — without
                // this the reason the message cannot go is never spoken.
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
    }
}

private const val HOLD_HINT_SWEEP_MS = 450
private const val HOLD_HINT_FADE_MS = 120

/** The pill the composer's glass is cut to. */
internal val ComposerGlassShape = RoundedCornerShape(24.dp)

/**
 * Puts [marker] before and after the selection, outside any space at its edges so the markers
 * still open and close, and keeps the same text selected. Monospace over several lines is a block. Nothing happens with no selection.
 */
private fun TextFieldState.wrapSelection(marker: String) {
    edit {
        val selected = selection
        if (selected.collapsed) return@edit
        var start = selected.min
        var end = selected.max
        while (start < end && asCharSequence()[start].isWhitespace()) start++
        while (end > start && asCharSequence()[end - 1].isWhitespace()) end--
        if (start == end) return@edit
        val wrap = if (marker == TextFormatting.Style.Mono.marker && asCharSequence().substring(start, end).contains('\n')) TextFormatting.Style.Block.marker else marker
        replace(end, end, wrap)
        replace(start, start, wrap)
        selection = TextRange(start + wrap.length, end + wrap.length)
    }
}
