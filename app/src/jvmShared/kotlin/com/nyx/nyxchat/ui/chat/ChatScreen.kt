package com.nyx.nyxchat.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendAvailability
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.chat.DoubleTapOutcome
import com.nyx.nyxchat.domain.chat.DoubleTapRules
import com.nyx.nyxchat.domain.chat.EditRules
import com.nyx.nyxchat.domain.chat.PinRules
import com.nyx.nyxchat.domain.control.VerifyLinkCodec
import com.nyx.nyxchat.domain.gcall.GroupCallJoin
import com.nyx.nyxchat.domain.gcall.GroupCallOrigin
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DoubleTapKind
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.canBeCalled
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.call.rememberCallStarter
import com.nyx.nyxchat.ui.chat.components.ChatBlockedBar
import com.nyx.nyxchat.ui.chat.components.ChatSearchHeader
import com.nyx.nyxchat.ui.chat.components.ChatSearchNavigationBar
import com.nyx.nyxchat.ui.chat.components.ChatStatusBanner
import com.nyx.nyxchat.ui.chat.components.DeleteMessagesSheet
import com.nyx.nyxchat.ui.chat.components.FloatingDatePill
import com.nyx.nyxchat.ui.chat.components.ForwardPickerSheet
import com.nyx.nyxchat.ui.chat.components.JumpToLatestHalo
import com.nyx.nyxchat.ui.chat.components.JumpToLatestOverlay
import com.nyx.nyxchat.ui.chat.components.LinkConfirmModal
import com.nyx.nyxchat.ui.chat.components.MessageSelectionPanel
import com.nyx.nyxchat.ui.chat.components.PinBanner
import com.nyx.nyxchat.ui.chat.components.PinDurationSheet
import com.nyx.nyxchat.ui.chat.components.ReactionPickerBar
import com.nyx.nyxchat.ui.chat.components.ReactionPickerSheet
import com.nyx.nyxchat.ui.chat.components.SelectTextSheet
import com.nyx.nyxchat.ui.chat.components.UnpinSheet
import com.nyx.nyxchat.ui.chat.components.WhistleVoiceWarningModal
import com.nyx.nyxchat.ui.chat.pins.MessagePinsViewModel
import com.nyx.nyxchat.ui.chat.reactions.MessageReactionsViewModel
import com.nyx.nyxchat.ui.chat.reminder.ExactReminderSheet
import com.nyx.nyxchat.ui.chat.reminder.NoteRemindersViewModel
import com.nyx.nyxchat.ui.chat.reminder.ReminderSheet
import com.nyx.nyxchat.ui.chat.schedule.ScheduledSendHost
import com.nyx.nyxchat.ui.chat.schedule.ScheduledSendViewModel
import com.nyx.nyxchat.ui.chat.selection.MessageAction
import com.nyx.nyxchat.ui.chat.selection.MessageSelectionRules
import com.nyx.nyxchat.ui.chat.selection.MessageSelectionViewModel
import com.nyx.nyxchat.ui.components.CenteredProgress
import com.nyx.nyxchat.ui.components.ErrorState
import com.nyx.nyxchat.ui.components.GlassBackdrop
import com.nyx.nyxchat.ui.components.GlassScene
import com.nyx.nyxchat.ui.components.glassGround
import com.nyx.nyxchat.ui.gcall.ChatGroupCallViewModel
import com.nyx.nyxchat.ui.gcall.GroupCallHeader
import com.nyx.nyxchat.ui.gcall.GroupCallStrip
import com.nyx.nyxchat.ui.gcall.groupCallHeader
import com.nyx.nyxchat.ui.gcall.rememberGroupCallStarter
import com.nyx.nyxchat.ui.gcall.withLiveCall
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeTone
import com.nyx.nyxchat.ui.inapp.TransientNotices
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.platform.BackHandler
import com.nyx.nyxchat.ui.platform.EscapeHandler
import com.nyx.nyxchat.ui.platform.LocalChatSearches
import com.nyx.nyxchat.ui.platform.currentLocale
import com.nyx.nyxchat.ui.platform.openExactAlarmSettings
import com.nyx.nyxchat.ui.platform.showGroupCall
import com.nyx.nyxchat.ui.security.ProtectedSurface
import com.nyx.nyxchat.ui.selection.SelectionTopBar
import com.nyx.nyxchat.ui.share.SharedContentClaim
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.utils.rememberPlatformContext
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/**
 * Individual Chat Screen
 * Displays conversation between current user and another participant
 *
 * @param conversationId The ID of the conversation to display
 * @param scrollToMessageId Optional message ID to scroll to (from search results)
 * @param navigationHandler Navigation handler for back navigation
 * @param viewModel The ChatViewModel
 */
@OptIn(ExperimentalMaterial3Api::class, FlowPreview::class)
@Composable
fun ChatScreen(
    conversationId: String,
    scrollToMessageId: String? = null,
    navigationHandler: NavigationHandler,
    viewModel: ChatViewModel = hiltViewModel(),
) {
    LaunchedEffect(scrollToMessageId) {
        if (scrollToMessageId != null) {
            viewModel.jumpToMessage(scrollToMessageId)
        }
    }
    // Items another app shared into this chat go to the composer, never straight out
    SharedContentClaim(conversationId = conversationId, onClaimed = viewModel::onShareClaimed)
    ComposerDrops(onFiles = viewModel::onSharedIn, onImages = viewModel::onImagesReceived)
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val viewerRequests = hiltViewModel<ChatViewerRequestsViewModel>().requests
    val viewerRequest by viewerRequests.pending.collectAsStateWithLifecycle()
    LaunchedEffect(viewerRequest) {
        val request = viewerRequest?.takeIf { it.conversationId == conversationId } ?: return@LaunchedEffect
        viewerRequests.serve(
            request = request,
            jumpTo = viewModel::jumpToMessage,
            messageHeld = { id ->
                withTimeoutOrNull(VIEWER_REPLY_WAIT_MS) { snapshotFlow { uiState.messages.any { it.id == id } }.first { it } } != null
            },
            canReply = { uiState.canReply },
            startReply = viewModel::startReply,
        )
    }
    val keyboardController = LocalSoftwareKeyboardController.current

    val context = rememberPlatformContext()
    val callViewModel: ChatCallViewModel = hiltViewModel()
    val callListed by callViewModel.listed.collectAsStateWithLifecycle()
    val callTor by callViewModel.tor.collectAsStateWithLifecycle()
    val ownDid = uiState.conversation?.participants?.firstOrNull { it.isCurrentUser }?.userId
    val callMailbox by rememberCallMailbox(ownDid, uiState.takesActions, callViewModel::isMailbox)
    val groupCallViewModel: ChatGroupCallViewModel = hiltViewModel()
    val isGroupChat = uiState.conversation?.let { it.type == ConversationType.GROUP && it.status == ConversationStatus.ACTIVE } == true
    // No call is started or joined in a chat this device cannot write in yet, or may not call from; the rows of past calls stay
    val callsHere by remember(conversationId) { callViewModel.callsHere(conversationId) }.collectAsStateWithLifecycle(true)
    val takesGroupCalls = isGroupChat && uiState.takesActions && callsHere
    val groupListed by groupCallViewModel.listed.collectAsStateWithLifecycle()
    val groupCallable by produceState(false, conversationId, takesGroupCalls) { value = takesGroupCalls && groupCallViewModel.canCall(conversationId) }
    val groupEntry = groupCallViewModel.entry(groupCallable, groupListed, callTor, callMailbox)
    val startGroupCall = rememberGroupCallStarter(groupCallViewModel)
    val startCall = rememberCallStarter(callViewModel)
    val liveGroupCall by remember(conversationId, takesGroupCalls) { if (takesGroupCalls) groupCallViewModel.live(conversationId) else flowOf(null) }.collectAsStateWithLifecycle(null)
    val engagedGroupCall by remember(conversationId, takesGroupCalls) { if (takesGroupCalls) groupCallViewModel.engagedCallIdIn(conversationId) else flowOf(null) }.collectAsStateWithLifecycle(null)
    val groupAsking by groupCallViewModel.asking.collectAsStateWithLifecycle()
    // A look that joins no call has nothing to say while the rooms are still asked
    val groupStrip = liveGroupCall != null || (groupAsking && LocalChatLook.current.liveGroupStrip == null)
    val groupHeader = if (takesGroupCalls) groupCallHeader(groupEntry, liveGroupCall, engagedGroupCall) else GroupCallHeader.Hidden
    val headerJoin = groupHeader as? GroupCallHeader.Join
    // A group whose call is on keeps the starts: a tap on either joins that call
    val callEntry = if (isGroupChat) {
        if (groupHeader == GroupCallHeader.Hidden) ChatCallEntry.Hidden else ChatCallEntry.Ready
    } else {
        callViewModel.entry(callsHere && uiState.actingConversation?.canBeCalled() == true, callListed, callTor, callMailbox)
    }
    val notifier = LocalInAppNotifier.current
    val scope = rememberCoroutineScope()
    // The one way into a group call that is on, from the header, the menu, the strip and its row: never a second call
    val joinGroupCall: (GroupCallJoin) -> Unit = { join ->
        when {
            join.callId == engagedGroupCall -> showGroupCall(context)
            groupCallViewModel.isBusy() -> notifier.show(R.string.gcall_error_busy, NoticeTone.Info)
            else -> showGroupCall(context, join)
        }
    }
    val requestCall: (CallMedia) -> Unit = { media ->
        val joinTapped = { callId: String -> joinGroupCall(GroupCallJoin(callId, GroupCallOrigin.CALL_BUTTON, media == CallMedia.VIDEO)) }
        when {
            !isGroupChat -> startCall(conversationId, media, callEntry)
            headerJoin != null -> joinTapped(headerJoin.callId)
            // A call the strip is still asking the room about is joined too
            else -> groupCallViewModel.callOrJoin(conversationId, start = { startGroupCall(conversationId, media == CallMedia.VIDEO, groupEntry) }, join = joinTapped)
        }
    }

    val look = LocalChatLook.current
    val headerFrame = if (look.header == null) Modifier else Modifier.background(NyxTheme.colors.background).padding(start = look.headerStart)
    val microphone = rememberChatMicrophone(viewModel, uiState.isWhistle)

    TransientNotices(viewModel.transientMessages)

    var floatingPill by remember { mutableStateOf(FloatingPill()) }
    var listTopPx by remember { mutableIntStateOf(0) }
    var pinBannerHeightPx by remember { mutableIntStateOf(0) }

    val modalHazeState = remember { HazeState() }

    // Flattened to one row list so a message id maps to a single LazyColumn index, which search
    // results scroll to
    val listState = rememberLazyListState()
    // Read inside the strip's player through a lambda, so the 250 ms position ticks recompose it and not the composer
    val voiceDraftPlayback = remember { derivedStateOf { uiState.voicePlayback?.takeIf { it.attachmentId == uiState.pendingVoiceNote?.id } } }
    val sortedMessages = uiState.sortedMessages
    // A message past its time stays stored until the sweep takes it (one that waited to go out does for long): the rows are built again when the next time comes
    var expiryTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(sortedMessages, expiryTick) {
        val next = sortedMessages.mapNotNull { it.expiresAt }.filter { it > System.currentTimeMillis() }.minOrNull() ?: return@LaunchedEffect
        while (System.currentTimeMillis() < next) delay(minOf(next - System.currentTimeMillis(), 30_000L))
        expiryTick++
    }
    val currentUserDid = uiState.currentUserDid
    val attachmentSendFailures = uiState.attachmentSendFailures
    val canExportAttachments = uiState.canExportAttachments
    val isWhistle = uiState.isWhistle
    if (isWhistle) ProtectedSurface()
    val olderQuoted = uiState.olderQuoted
    val showsEncryptionNotice = !uiState.hasOlderMessages
    val loggedCalls by remember(conversationId, isGroupChat) { if (isGroupChat) groupCallViewModel.rows(conversationId) else callViewModel.calls(conversationId) }.collectAsStateWithLifecycle(emptyList())
    val calls = remember(loggedCalls, liveGroupCall) { withLiveCall(loggedCalls, liveGroupCall) }
    val pinsViewModel: MessagePinsViewModel = hiltViewModel()
    val pins by pinsViewModel.pins.collectAsStateWithLifecycle()
    val pinBanner by pinsViewModel.banner.collectAsStateWithLifecycle()
    val remindersViewModel: NoteRemindersViewModel = hiltViewModel()
    var groupStripHeightPx by remember { mutableIntStateOf(0) }
    val bannerHeightPx = (if (pinBanner == null) 0 else pinBannerHeightPx) + (if (groupStrip) groupStripHeightPx else 0)
    val pinnedIds = remember(pins) { pins.mapTo(HashSet()) { it.messageId } }
    val knownMemberDids = uiState.knownMemberDids
    val payViewModel: ChatPayViewModel = hiltViewModel()
    val unfunded by payViewModel.needsSubscription.collectAsStateWithLifecycle()
    val peerDid = uiState.conversation?.participants?.firstOrNull { !it.isCurrentUser }?.userId
    val needsSubscriptionFrom = uiState.otherParticipant.takeIf { uiState.conversation?.type == ConversationType.DIRECT && peerDid in unfunded }
    val locale = currentLocale()
    val rows = remember(locale, sortedMessages, expiryTick, currentUserDid, attachmentSendFailures, canExportAttachments, isWhistle, olderQuoted, showsEncryptionNotice, calls, pinnedIds, uiState.unreadAnchor, knownMemberDids, needsSubscriptionFrom) {
        buildChatRows(sortedMessages, currentUserDid, attachmentSendFailures, canExportAttachments, isWhistle, olderQuoted, showsEncryptionNotice, now = System.currentTimeMillis(), calls = calls, pinnedIds = pinnedIds, unreadAnchor = uiState.unreadAnchor, knownMemberDids = knownMemberDids, needsSubscriptionFrom = needsSubscriptionFrom, hasOlderMessages = uiState.hasOlderMessages, locale = locale)
    }

    val scroll = rememberChatListScroll(uiState, viewModel, rows, listState)

    // In a whistle thread a tapped link first asks, with the whole address, because there a link
    // can come from anyone who got hold of the thread.
    val haptics = LocalHapticFeedback.current
    val copyToClipboard = rememberCopyToClipboard()
    var linkToConfirm by remember { mutableStateOf<String?>(null) }
    val openExternally: (String) -> Unit = { url ->
        if (VerifyLinkCodec.pointsAtVerification(url)) {
            // A verification link verifies only from the outside channel it was sent over
            notifier.show(R.string.chat_link_verify_outside, NoticeTone.Info)
        } else if (!LinkOpener.open(context, url)) {
            notifier.show(R.string.chat_link_no_app, NoticeTone.Error)
        }
    }
    // Until the conversation is known it may be a whistle, so the link asks first; so does every
    // link while Tor is on for all chats, since the browser does not go through it
    val confirmsLinks = isWhistle || uiState.conversation == null || uiState.torForAll
    val openLink: (String) -> Unit = { url -> if (confirmsLinks) linkToConfirm = url else openExternally(url) }
    val copyLink: (String) -> Unit = { url -> copyToClipboard(url, R.string.chat_link_copied) }

    // The list scrolls behind the composer, so its bottom padding keeps the newest message clear
    // of it, growing by the height of the reason a whistle draft over its limit shows under the
    // field. A closed whistle, a group we left and a conversation still loading have no composer,
    // so the list keeps only the air at its top.
    val showsComposer = uiState.showsComposer
    var composerFooterHeightPx by remember { mutableIntStateOf(0) }
    // The selection strip above the field and the attach hint under it grow the composer too
    var composerExtrasHeightPx by remember { mutableIntStateOf(0) }
    val composerFooterHeight = with(LocalDensity.current) {
        ((if (uiState.messageLimit != null) composerFooterHeightPx else 0) + composerExtrasHeightPx).toDp()
    }
    val selectionViewModel: MessageSelectionViewModel = hiltViewModel()
    val selection by selectionViewModel.state.collectAsStateWithLifecycle()
    val selecting = selection.isSelecting
    val selectedMessages = remember(sortedMessages, selection.selectedIds) {
        sortedMessages.filter { it.id in selection.selectedIds }
    }
    val selectionActions = remember(selectedMessages, uiState.conversation, uiState.takesActions, uiState.canReply, currentUserDid, pinnedIds) {
        MessageSelectionRules.actionsOf(selectedMessages, uiState.conversation, uiState.canReply, isOwn = { isOwnMessage(it.senderId, currentUserDid) }, pinnedIds = pinnedIds, takesActions = uiState.takesActions)
    }
    val reactionsViewModel: MessageReactionsViewModel = hiltViewModel()
    val reactions by reactionsViewModel.reactions.collectAsStateWithLifecycle()
    val reactionStrips = remember(reactions, currentUserDid) { reactionStripsOf(reactions, currentUserDid) }
    val scheduledViewModel: ScheduledSendViewModel = hiltViewModel()
    val scheduleSheet by scheduledViewModel.sheet.collectAsStateWithLifecycle()
    val barSlots by reactionsViewModel.barSlots.collectAsStateWithLifecycle()
    val recentReactions by reactionsViewModel.recent.collectAsStateWithLifecycle()
    var moreReactionsFor by remember { mutableStateOf<String?>(null) }
    // The text itself, never its id: it is not saved with the screen, so a rotation closes the sheet rather than store a message
    var selectableText by remember { mutableStateOf<String?>(null) }
    val doubleTapViewModel: DoubleTapViewModel = hiltViewModel()
    val doubleTap by doubleTapViewModel.choice.collectAsStateWithLifecycle()
    val onDoubleTap: (String) -> Unit = { id ->
        sortedMessages.firstOrNull { it.id == id }?.let { message ->
            val isOwn = isOwnMessage(message.senderId, currentUserDid)
            when (val outcome = DoubleTapRules.resolve(doubleTap, message, uiState.actingConversation, uiState.canReply, isOwn)) {
                null -> Unit
                else -> {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    when (outcome) {
                        is DoubleTapOutcome.React -> reactionsViewModel.react(id, outcome.emoji)
                        DoubleTapOutcome.Reply -> viewModel.startReply(id)
                        DoubleTapOutcome.Edit -> viewModel.startEdit(id)
                    }
                }
            }
        }
    }
    val reactionTarget = remember(selectedMessages, uiState.actingConversation) {
        MessageSelectionRules.reactionTarget(selectedMessages, uiState.actingConversation)
    }
    val canDeleteForEveryone = remember(selectedMessages, uiState.actingConversation, currentUserDid) {
        MessageSelectionRules.canDeleteForEveryone(selectedMessages, uiState.actingConversation) { isOwnMessage(it.senderId, currentUserDid) }
    }
    // A selected message that expired or was deleted by its author is dropped from the selection
    LaunchedEffect(sortedMessages) {
        selectionViewModel.retain(sortedMessages.mapTo(HashSet()) { it.id })
    }
    TransientNotices(selectionViewModel.notices)
    TransientNotices(reactionsViewModel.notices)
    TransientNotices(pinsViewModel.notices)
    TransientNotices(remindersViewModel.notices)
    TransientNotices(scheduledViewModel.notices)
    // The one handler of an action, on the selection or on the message whose own menu offers it
    val onMessageAction: (MessageAction, List<Message>) -> Unit = { action, targets ->
        val only = targets.singleOrNull()
        // Null while selecting: the sheet then asks about the whole selection
        val fromMenu = only?.id?.takeUnless { selecting }
        when (action) {
            MessageAction.COPY -> MessageSelectionRules.copyText(targets)?.let { text ->
                selectionViewModel.clear()
                copyToClipboard(text, R.string.message_copied)
            }
            MessageAction.SELECT_TEXT -> {
                selectableText = MessageSelectionRules.selectTextTarget(targets)?.content
                selectionViewModel.clear()
            }
            MessageAction.EDIT -> {
                only?.let { viewModel.startEdit(it.id) }
                selectionViewModel.clear()
            }
            MessageAction.FORWARD -> selectionViewModel.openForward(fromMenu)
            MessageAction.PIN -> {
                only?.let { pinsViewModel.askDuration(it.id) }
                selectionViewModel.clear()
            }
            MessageAction.UNPIN -> {
                only?.let { pinsViewModel.unpin(it.id) }
                selectionViewModel.clear()
            }
            MessageAction.REMIND, MessageAction.EDIT_REMINDER -> {
                only?.let { remindersViewModel.open(it.id, it.reminder) }
                selectionViewModel.clear()
            }
            MessageAction.REMOVE_REMINDER -> {
                only?.let { remindersViewModel.remove(it.id) }
                selectionViewModel.clear()
            }
            MessageAction.DELETE -> selectionViewModel.askDelete(fromMenu)
        }
    }
    val pickReaction: (String, String) -> Unit = { id, emoji ->
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        reactionsViewModel.react(id, emoji)
        selectionViewModel.clear()
    }
    val messageMenu: (String) -> MessageMenuUi? = { id ->
        sortedMessages.firstOrNull { it.id == id }?.let { message ->
            messageMenuOf(
                message = message,
                conversation = uiState.conversation,
                canReply = uiState.canReply,
                isOwn = { isOwnMessage(it.senderId, currentUserDid) },
                pinnedIds = pinnedIds,
                quickReactions = barSlots,
                heldReaction = reactionStrips[id]?.ownEmoji,
                onReply = { viewModel.startReply(id) },
                onReact = { emoji -> pickReaction(id, emoji) },
                onMoreReactions = { moreReactionsFor = id },
                onAction = { action -> onMessageAction(action, listOf(message)) },
                onSelect = { selectionViewModel.start(id) },
                takesActions = uiState.takesActions,
            )
        }
    }

    val isSearching = uiState.isSearching
    // The search bar replaces the composer, so a closed conversation gets one too; its height is
    // fixed, unlike the composer's, which can grow
    val listBottomPadding = if (isSearching || selecting || uiState.isBlocked) {
        // The picker of a single selected message stands on the bar, so the list keeps clear of it too
        Dimensions.chatListBottomPadding + if (selecting && reactionTarget != null) Dimensions.minTouchTarget else 0.dp
    } else if (showsComposer) {
        Dimensions.chatListBottomPadding + composerFooterHeight
    } else {
        Dimensions.chatListTopPadding
    }

    // What stands under the messages, measured for a look whose list ends above it
    var barHeightPx by remember { mutableIntStateOf(0) }
    val barMeasure = Modifier.onSizeChanged { barHeightPx = it.height }.then(look.belowList)
    val selectionPanel = selecting && look.selectionHeader == null
    val showsBar = selectionPanel || (isSearching && look.searchHeader == null) || uiState.isBlocked || showsComposer
    val barHeight = if (look.listEndsAtComposer && showsBar) with(LocalDensity.current) { barHeightPx.toDp() } else 0.dp
    // A held voice note floats over the messages, so the list runs on under it and keeps its height free at the end
    val floatingHeight = if (uiState.pendingVoiceNote != null && !uiState.isEditing) {
        with(LocalDensity.current) { composerExtrasHeightPx.toDp() }.coerceAtMost(barHeight)
    } else {
        0.dp
    }

    // A whistle can close mid-draft; the field leaves with the composer, so the keyboard must not
    // stay up over nothing to type into. Also runs on entry, which drops a keyboard carried over
    // from the previous screen, and when the camera covers the composer.
    LaunchedEffect(showsComposer, uiState.showCamera) {
        if (!showsComposer || uiState.showCamera) keyboardController?.hide()
    }

    // System back leaves search before it leaves the chat, and selection before either
    BackHandler(enabled = isSearching && !selecting) {
        viewModel.onSearchClosed()
    }
    BackHandler(enabled = selecting) {
        selectionViewModel.clear()
    }
    EscapeHandler(enabled = uiState.isEditing, onEscape = viewModel::cancelEdit)
    LaunchedEffect(isSearching) {
        if (!isSearching) keyboardController?.hide()
    }
    val searches = LocalChatSearches.current
    LaunchedEffect(searches) {
        searches.collect { if (!viewModel.uiState.value.isSearching) viewModel.onSearchStarted() }
    }

    GlassScene {
        val wall = Modifier.background(NyxTheme.colors.background).chatWallpaper(enabled = uiState.conversation != null)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (look.ground == null) wall else Modifier)
                .imePadding(), // Handle keyboard padding
        ) {
            look.ground?.let { Box(Modifier.matchParentSize().glassGround(it).then(wall)) }
            GlassBackdrop(Modifier.fillMaxSize().hazeSource(state = modalHazeState)) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                ) {
                    val headerTitle = if (uiState.isNoteToSelf) {
                        stringResource(R.string.note_to_self_title)
                    } else {
                        uiState.headerTitle ?: stringResource(R.string.chat_unknown_user)
                    }
                    if (selecting) {
                        val bar = ChatSelectionUi(
                            count = selection.count,
                            actions = selectionActions,
                            onAction = { onMessageAction(it, selectedMessages) },
                            onExit = selectionViewModel::clear,
                        )
                        look.selectionHeader?.invoke(bar) ?: SelectionTopBar(
                            count = selection.count,
                            onExit = selectionViewModel::clear,
                            modifier = headerFrame,
                        )
                    } else if (isSearching) {
                        val search = ChatSearchUi(
                            query = uiState.searchQuery,
                            position = uiState.searchIndex + 1,
                            total = uiState.searchMatchIds.size,
                            noResults = uiState.searchHasNoResults,
                            canGoOlder = uiState.canSearchOlder,
                            canGoNewer = uiState.canSearchNewer,
                            onQueryChange = viewModel::onSearchQueryChanged,
                            onOlder = viewModel::onSearchOlder,
                            onNewer = viewModel::onSearchNewer,
                            onClose = viewModel::onSearchClosed,
                        )
                        look.searchHeader?.invoke(search) ?: ChatSearchHeader(
                            query = uiState.searchQuery,
                            onQueryChange = viewModel::onSearchQueryChanged,
                            onClose = viewModel::onSearchClosed,
                        )
                    } else {
                        val header = ChatHeaderUi(
                            title = headerTitle,
                            // One-to-one chats show nothing: there is no presence signal. A group we are
                            // no longer in shows nothing either: its member list is frozen.
                            subtitle = if (uiState.isGroup && !uiState.isGroupLeft) {
                                pluralStringResource(
                                    id = R.plurals.group_member_count,
                                    count = uiState.memberCount,
                                    uiState.memberCount,
                                )
                            } else if (uiState.isBlocked) {
                                stringResource(R.string.chat_blocked_subtitle)
                            } else {
                                null
                            },
                            avatar = { size, corner -> ChatHeaderAvatar(uiState, headerTitle, conversationId, size, corner) },
                            isGroup = uiState.isGroup,
                            isMuted = uiState.isMuted,
                            isMailbox = callMailbox,
                            onBack = viewModel::navigateBack,
                            onOpenMembers = viewModel::onHeaderClicked,
                            onSearch = viewModel::onSearchStarted,
                            onMore = viewModel::onMoreOptions,
                            onCall = if (headerOffersCall(uiState.isGroup, callEntry)) requestCall else null,
                        )
                        look.header?.invoke(header) ?: ChatHeader(header)
                    }

                    // Without a composer, this is the only thing saying why
                    ChatStatusBanner(
                        // Opaque: the banner's wash is mixed over the chat background, not the wallpaper
                        modifier = Modifier.background(NyxTheme.colors.background),
                        isWhistlePending = uiState.isWhistlePending,
                        isWhistleClosed = uiState.isWhistleClosed,
                        isGroupLeft = uiState.isGroupLeft,
                        isGroupRemoved = uiState.isGroupRemoved,
                        chatSetup = uiState.chatSetup.takeUnless { uiState.isBlocked },
                        chatSetupOffered = uiState.chatSetupOffered,
                        pendingConnection = uiState.pendingConnection,
                        whistleNotice = uiState.whistleNotice,
                        onOpenTorSettings = { navigationHandler.navigate(Destinations.TOR_SETTINGS) { launchSingleTop = true } },
                    )

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .onGloballyPositioned { listTopPx = it.positionInParent().y.roundToInt() },
                    ) {
                        if (uiState.isReady) {
                            MessagesContent(
                                rows = rows,
                                state = uiState,
                                listState = listState,
                                highlightedMessageId = scroll.highlightedMessageId,
                                searchQuery = uiState.searchedQuery,
                                currentSearchMatchId = uiState.currentSearchMatchId,
                                onRetryMessage = viewModel::onRetryMessage,
                                onAttachmentAction = viewModel::onAttachmentAction,
                                onVoiceSeek = viewModel::onVoiceSeek,
                                onVoiceSpeedCycle = viewModel::onVoiceSpeedCycle,
                                onOpenViewOnce = viewModel::onViewOnceOpen,
                                onReply = viewModel::startReply,
                                onQuoteClick = viewModel::jumpToMessage,
                                onPinLineClick = viewModel::jumpToRef,
                                onLiveCallClick = if (takesGroupCalls) ({ joinGroupCall(GroupCallJoin(it, GroupCallOrigin.STRIP)) }) else null,
                                onNeedsSubscriptionClick = payViewModel::openPaywall,
                                onLinkClick = openLink,
                                onLinkCopy = copyLink,
                                selectedIds = if (selecting) selection.selectedIds else emptySet(),
                                messageMenu = messageMenu,
                                onSelectStart = selectionViewModel::start,
                                onSelectToggle = selectionViewModel::toggle,
                                onScheduledClick = scheduledViewModel::openMenu,
                                reactions = reactionStrips,
                                onReactionClick = { id, emoji -> if (uiState.takesActions) reactionsViewModel.react(id, emoji) },
                                onDoubleTap = onDoubleTap.takeIf { doubleTap.kind != DoubleTapKind.OFF },
                                onShowReactors = reactionsViewModel::showReactors,
                                bottomPadding = if (look.listEndsAtComposer) Dimensions.spacingSmall + floatingHeight else listBottomPadding,
                                topPadding = with(LocalDensity.current) { bannerHeightPx.toDp() },
                                onFloatingPill = { floatingPill = it },
                                modifier = Modifier.fillMaxSize(),
                            )
                            if (uiState.isJumping) {
                                LinearProgressIndicator(
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .fillMaxWidth(),
                                )
                            }
                        } else if (uiState.isLoadingMessages || uiState.isLoadingConversation) {
                            CenteredProgress(color = NyxTheme.colors.content)
                        } else if (uiState.error != null) {
                            ErrorState(
                                title = stringResource(R.string.error_state_chat_title),
                                message = stringResource(R.string.error_state_body_device),
                                onRetry = viewModel::retryLoading,
                            )
                        }
                    }
                    if (look.listEndsAtComposer) Spacer(Modifier.height(barHeight - floatingHeight))
                }
            }

            // A sibling of the message list's backdrop, so its glass blurs the rows that scroll under it
            pinBanner?.let { banner ->
                PinBanner(
                    pin = banner.pin,
                    senderName = if (isOwnMessage(banner.pin.senderId, currentUserDid)) {
                        stringResource(R.string.chat_reply_to_you)
                    } else {
                        uiState.senderNameFor(banner.pin.senderId) ?: stringResource(R.string.chat_unknown_user)
                    },
                    position = banner.position,
                    total = banner.total,
                    onClick = {
                        viewModel.jumpToMessage(banner.pin.messageId)
                        pinsViewModel.showNextPin()
                    },
                    onUnpinClick = if (PinRules.takesPins(uiState.actingConversation)) ({ pinsViewModel.offerUnpin(banner.pin.messageId) }) else null,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .offset { IntOffset(0, listTopPx) }
                        .onSizeChanged { pinBannerHeightPx = it.height },
                )
            }
            if (groupStrip) {
                val place = Modifier
                    .align(Alignment.TopCenter)
                    .offset { IntOffset(0, listTopPx + (if (pinBanner == null) 0 else pinBannerHeightPx)) }
                    .onSizeChanged { groupStripHeightPx = it.height }
                look.liveGroupStrip?.invoke(place) ?: GroupCallStrip(
                    inIt = liveGroupCall != null && liveGroupCall?.callId == engagedGroupCall,
                    onClick = liveGroupCall?.let { call -> ({ joinGroupCall(GroupCallJoin(call.callId, GroupCallOrigin.STRIP)) }) },
                    modifier = place,
                )
            }
            FloatingDatePill(
                date = floatingPill.date,
                visible = floatingPill.visible,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset { IntOffset(0, listTopPx + bannerHeightPx) }
                    .padding(top = Dimensions.spacingMedium),
            )

            // A sibling of the message list's backdrop, not a child of it, so its glass blurs the list
            JumpToLatestOverlay(
                visible = uiState.isReady && scroll.awayFromLatest && !isSearching,
                unseenCount = scroll.unseenCount,
                onClick = { scope.launch { listState.animateScrollToItem(0) } },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp - JumpToLatestHalo, bottom = ((if (look.listEndsAtComposer) barHeight else listBottomPadding) + JUMP_BUTTON_GAP - JumpToLatestHalo).coerceAtLeast(0.dp)),
            )

            // None until the conversation row loads, so a closed whistle never flashes one
            if (selecting) {
                if (selectionPanel) {
                    MessageSelectionPanel(
                        modifier = Modifier.align(Alignment.BottomCenter).then(barMeasure),
                        reactions = reactionTarget?.let { target ->
                            {
                                ReactionPickerBar(
                                    slots = barSlots,
                                    held = reactionStrips[target.id]?.ownEmoji,
                                    onMore = { moreReactionsFor = target.id },
                                    onPick = { emoji -> pickReaction(target.id, emoji) },
                                )
                            }
                        },
                        actions = selectionActions,
                        onAction = { onMessageAction(it, selectedMessages) },
                    )
                }
            } else if (isSearching && look.searchHeader == null) {
                // Where the composer is, so the arrows stay under the thumb and above the keyboard
                ChatSearchNavigationBar(
                    position = uiState.searchIndex + 1,
                    total = uiState.searchMatchIds.size,
                    noResults = uiState.searchHasNoResults,
                    canGoOlder = uiState.canSearchOlder,
                    canGoNewer = uiState.canSearchNewer,
                    onOlder = viewModel::onSearchOlder,
                    onNewer = viewModel::onSearchNewer,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .then(barMeasure)
                        .padding(look.composerPadding)
                        .composerFill(ComposerGlassShape),
                )
            } else if (uiState.isBlocked) {
                ChatBlockedBar(
                    name = uiState.headerTitle ?: stringResource(R.string.chat_unknown_user),
                    onUnblock = { callViewModel.block(conversationId, false) },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .then(barMeasure)
                        .padding(look.composerPadding)
                        .composerFill(ComposerGlassShape),
                )
            } else if (showsComposer) {
                Box(
                    modifier = Modifier.align(Alignment.BottomCenter).then(barMeasure),
                ) {
                    MessageInputSection(
                        fieldState = viewModel.inputField,
                        onImagesReceived = if (uiState.isEditing) null else viewModel::onImagesReceived,
                        // The keyboard stays up after Send: the next message usually follows
                        onSendMessage = viewModel::sendMessage,
                        onEditLast = {
                            sortedMessages.lastOrNull { EditRules.canEdit(it, uiState.conversation, isOwnMessage(it.senderId, currentUserDid)) }
                                ?.let { viewModel.startEdit(it.id) }
                        },
                        // A long press on Send picks a time for the draft instead
                        onScheduleClick = if (uiState.canScheduleDraft && canScheduleSend) scheduledViewModel::openDraftSheet else null,
                        canSendDraft = uiState.canSendDraft,
                        characterLimit = uiState.messageLimit,
                        isOverLimit = uiState.isMessageOverLimit,
                        showTooLong = uiState.messageTooLong,
                        onFooterHeightChange = { composerFooterHeightPx = it },
                        enabled = uiState.canSendMessage,
                        // Fails closed: a whistle never leaks a keystroke into personalised learning
                        isWhistle = uiState.conversation == null || uiState.isWhistle,
                        incognitoKeyboard = uiState.incognitoComposer,
                        attachAvailability = uiState.attachAvailability,
                        isAddingAttachments = uiState.isAddingAttachments,
                        onAttachClick = viewModel::onAttachClicked,
                        // Edit mode writes a text only: what the composer holds to send waits for it to end
                        pendingAttachments = if (uiState.isEditing || look.sendWindow != null) emptyList() else uiState.pendingAttachments,
                        onRemoveAttachment = viewModel::onRemoveAttachment,
                        onSendAsFileChange = viewModel::onSendAsFileChanged,
                        onEditAttachment = viewModel::onEditPhoto.takeIf { canEditPhotos },
                        offersSendAsFile = uiState.offersSendAsFile,
                        viewOnceOffered = uiState.showsViewOnce,
                        viewOnce = uiState.viewOnce,
                        onViewOnceChange = viewModel::onViewOnceChanged,
                        onExtrasHeightChange = { composerExtrasHeightPx = it },
                        replyingTo = uiState.replyingTo,
                        replyAuthor = uiState.replyingTo?.let { reply ->
                            if (isOwnMessage(reply.senderId, uiState.currentUserDid)) {
                                stringResource(R.string.chat_reply_to_you)
                            } else {
                                uiState.senderNameFor(reply.senderId) ?: stringResource(R.string.chat_unknown_user)
                            }
                        }.orEmpty(),
                        onCancelReply = viewModel::cancelReply,
                        mentionCandidates = uiState.mentionCandidates,
                        onMentionPicked = viewModel::onMentionPicked,
                        editingOriginal = uiState.editing?.original,
                        onCancelEdit = viewModel::cancelEdit,
                        // An attachment message carries no preview, so the card gives way while something is held
                        linkPreviewDraft = uiState.linkPreviewDraft.takeIf {
                            it !is LinkPreviewDraft.Dismissed && !uiState.hasPendingAttachments && uiState.pendingVoiceNote == null
                        },
                        onDismissLinkPreview = viewModel::dismissLinkPreview,
                        pendingVoiceNote = uiState.pendingVoiceNote.takeUnless { uiState.isEditing },
                        voiceNoteWarning = if (uiState.showsVoiceWarning) stringResource(R.string.attachment_whistle_warning_voice) else null,
                        onRemoveVoiceNote = viewModel::onRemoveVoiceNote,
                        voiceNotePlayback = { voiceDraftPlayback.value },
                        onVoiceNotePlay = viewModel::onVoiceDraftPlay,
                        onVoiceNoteSeek = viewModel::onVoiceDraftSeek,
                        onVoiceSpeedCycle = viewModel::onVoiceSpeedCycle,
                        showsVoiceRecorder = uiState.showsVoiceRecorder,
                        recorderStarted = uiState.isRecordingVoice,
                        voiceCapture = uiState.voiceCapture,
                        voiceMeter = viewModel.voiceMeter,
                        onVoicePress = microphone.onPress,
                        onVoiceRelease = viewModel::onVoiceRecordReleased,
                        onVoiceCancel = viewModel::onVoiceRecordCancelled,
                        onVoiceLock = viewModel::onVoiceRecordLocked,
                        onVoiceSend = viewModel::onVoiceRecordSent,
                        showVoiceHoldHint = uiState.showVoiceHoldHint,
                        microphoneRefusal = microphone.refusal.takeIf { uiState.showsVoiceRecorder },
                        onAllowMicrophone = microphone.onAllow,
                        focusRequest = microphone.focusRequest,
                    )
                }
            }

            ChatCoverScreens(uiState, viewModel)
        }
    }

    // Both shut when the selection ends, as acting on it ends it
    if (selection.confirmingDelete) {
        DeleteMessagesSheet(
            count = selection.count,
            canDeleteForEveryone = canDeleteForEveryone,
            isWhistle = isWhistle,
            onDeleteForMe = selectionViewModel::deleteForMe,
            onDeleteForEveryone = selectionViewModel::deleteForEveryone,
            onDismiss = selectionViewModel::dismissDelete,
            hazeState = modalHazeState,
        )
    }
    selectableText?.let { text ->
        SelectTextSheet(text = text, onDismiss = { selectableText = null }, hazeState = modalHazeState)
    }
    // Shut once the message is gone or takes no reaction any more
    moreReactionsFor?.takeIf { id -> MessageSelectionRules.reactionTarget(sortedMessages.filter { it.id == id }, uiState.actingConversation) != null }?.let { targetId ->
        ReactionPickerSheet(
            recent = recentReactions,
            onPick = { emoji ->
                pickReaction(targetId, emoji)
                moreReactionsFor = null
            },
            onDismiss = { moreReactionsFor = null },
            hazeState = modalHazeState,
        )
    }
    val pinChoiceId by pinsViewModel.choosingFor.collectAsStateWithLifecycle()
    if (pinChoiceId != null) {
        PinDurationSheet(onPin = pinsViewModel::pin, onDismiss = pinsViewModel::dismissDuration, hazeState = modalHazeState)
    }
    val unpinOfferId by pinsViewModel.offeringUnpin.collectAsStateWithLifecycle()
    if (unpinOfferId != null) {
        UnpinSheet(onUnpin = pinsViewModel::confirmUnpin, onDismiss = pinsViewModel::dismissUnpin, hazeState = modalHazeState)
    }
    val reminderSheet by remindersViewModel.sheet.collectAsStateWithLifecycle()
    reminderSheet?.let { sheet ->
        ReminderSheet(current = sheet.current, onSet = remindersViewModel::set, onDismiss = remindersViewModel::dismiss, hazeState = modalHazeState)
    }
    val explainingExact by remindersViewModel.explainingExact.collectAsStateWithLifecycle()
    if (explainingExact) {
        ExactReminderSheet(
            onAllow = {
                remindersViewModel.dismissExplainer()
                openExactAlarmSettings(context)
            },
            onDismiss = remindersViewModel::dismissExplainer,
            hazeState = modalHazeState,
        )
    }
    ReactorsSheetHost(uiState, reactions, reactionsViewModel, hazeState = modalHazeState)
    if (selection.forwarding) {
        ForwardPickerSheet(
            sourceConversationId = uiState.conversation?.id.orEmpty(),
            messageIds = selection.selectedIds.toList(),
            onDismiss = selectionViewModel::closeForward,
            onForwarded = {
                selectionViewModel.clear()
                notifier.show(R.string.forward_started, NoticeTone.Info)
            },
            hazeState = modalHazeState,
        )
    }

    look.sendWindow?.let { window ->
        if (uiState.pendingAttachments.isNotEmpty() && !uiState.isEditing) {
            window(
                SendUi(
                    state = uiState,
                    field = viewModel.inputField,
                    onRemove = viewModel::onRemoveAttachment,
                    onSendAsFile = viewModel::onSendAsFileChanged,
                    onViewOnce = viewModel::onViewOnceChanged,
                    onPhotos = viewModel::onPhotosPicked,
                    onDocuments = viewModel::onDocumentsPicked,
                    onMentionPicked = viewModel::onMentionPicked,
                    onSend = viewModel::sendMessage,
                    onSchedule = if (uiState.canScheduleDraft && canScheduleSend) scheduledViewModel::openDraftSheet else null,
                ),
            )
        }
    }
    look.dropHint?.let { hint ->
        val open = uiState.conversation
        val takesDrop = uiState.canSendMessage && uiState.attachAvailability is AttachmentSendAvailability.Available
        if (open != null && takesDrop && !uiState.isEditing) {
            hint(if (open.isNoteToSelf) stringResource(R.string.note_to_self_title) else open.displayName)
        }
    }

    ChatSheets(
        uiState = uiState,
        conversationId = conversationId,
        viewModel = viewModel,
        hazeState = modalHazeState,
        callEntry = callEntry,
        onCallClick = requestCall,
    )

    // Once, before the first voice note of any whistle thread
    if (microphone.warningVisible) {
        WhistleVoiceWarningModal(
            onWriteInstead = microphone.onWriteInstead,
            onRecordAnyway = microphone.onRecordAnyway,
            onDismiss = microphone.onRecordAnyway,
            hazeState = modalHazeState,
        )
    }

    // A link of a whistle thread, or of any chat while Tor is on for all, waits for a yes, with its whole address on screen
    linkToConfirm?.let { url ->
        LinkConfirmModal(
            url = url,
            onConfirm = {
                linkToConfirm = null
                openExternally(url)
            },
            onDismiss = { linkToConfirm = null },
            hazeState = modalHazeState,
        )
    }

    ScheduledSendHost(
        viewModel = scheduledViewModel,
        sheet = scheduleSheet,
        rows = rows,
        onScheduleDraft = viewModel::scheduleDraft,
        asksIncognito = ComposerKeyboard.asksIncognito(isWhistle, uiState.incognitoComposer),
        hazeState = modalHazeState,
    )
}

/** Air between the jump-to-latest button and the composer. */
/** How long a reply from the viewer waits for its message to reach the window. */
private const val VIEWER_REPLY_WAIT_MS = 3_000L

private val JUMP_BUTTON_GAP = 8.dp
