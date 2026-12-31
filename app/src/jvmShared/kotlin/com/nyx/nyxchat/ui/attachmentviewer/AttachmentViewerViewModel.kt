package com.nyx.nyxchat.ui.attachmentviewer

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.ExportAction
import com.nyx.nyxchat.domain.attachment.usecase.DownloadAttachmentParams
import com.nyx.nyxchat.domain.attachment.usecase.DownloadAttachmentUseCase
import com.nyx.nyxchat.domain.attachment.usecase.ExportAttachmentUseCase
import com.nyx.nyxchat.domain.chat.ForwardRules
import com.nyx.nyxchat.domain.chat.ReactionRules
import com.nyx.nyxchat.domain.chat.usecase.DeleteMessagesUseCase
import com.nyx.nyxchat.domain.chat.usecase.GetChatMessagesUseCase
import com.nyx.nyxchat.domain.chat.usecase.GetConversationByIdUseCase
import com.nyx.nyxchat.domain.devices.ObserveChatSetupUseCase
import com.nyx.nyxchat.domain.message.usecase.ConsumeViewOnceUseCase
import com.nyx.nyxchat.domain.message.usecase.OpenViewOnceUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.chat.AttachmentAction
import com.nyx.nyxchat.ui.chat.AttachmentExportController
import com.nyx.nyxchat.ui.chat.AttachmentUi
import com.nyx.nyxchat.ui.chat.ExportHandoverContracts
import com.nyx.nyxchat.ui.chat.PlaybackUi
import com.nyx.nyxchat.ui.chat.VoicePlaybackFactory
import com.nyx.nyxchat.ui.chat.components.isVisual
import com.nyx.nyxchat.ui.chat.isOwnMessage
import com.nyx.nyxchat.ui.chat.selection.MessageSelectionRules
import com.nyx.nyxchat.ui.chat.toAttachmentUi
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * What the viewer shows (`docs/protocols/attachments.md`, "On the device").
 *
 * @property item the item on screen as a bubble would draw it, which also says whether it can be
 *   opened; null while it loads, and once it is gone.
 * @property items the pictures and videos of the item's message, in message order, the item among
 *   them: the pages the viewer swipes through, and none other than this message's.
 * @property index where [item] stands in [items].
 * @property isLoading the conversation has not answered yet.
 * @property viewOnce the item is a received view-once photo or video: the screen is kept out of
 *   captures, offers no export, and the item is shown once.
 * @property message what the viewer says of the message that holds the item, null while it loads.
 * @property sheet the sheet that is up over the viewer, if any.
 * @property video the open video, for the screen to draw.
 * @property playback where that player stands.
 */
data class AttachmentViewerUiState(
    val item: AttachmentUi? = null,
    val isLoading: Boolean = true,
    val video: VideoSurface? = null,
    val playback: PlaybackUi? = null,
    val items: List<AttachmentUi> = listOfNotNull(item),
    val index: Int = 0,
    val viewOnce: Boolean = false,
    val message: ViewerMessage? = null,
    val sheet: ViewerSheet? = null,
    val muted: Boolean = false,
    /** A view-once item stays closed because this screen cannot be kept out of captures. */
    val refusedHere: Boolean = false,
) {
    /** The item is not here: deleted under the viewer, or never in this conversation. */
    val isMissing: Boolean
        get() = item == null && !isLoading
}

/** What the viewer shows and offers of the message that holds its items. */
data class ViewerMessage(
    val id: String,
    val sender: String?,
    val own: Boolean,
    val sentAt: Long,
    val caption: String?,
    val details: Map<String, AttachmentDetails>,
    val ownDid: String?,
    val canReply: Boolean,
    val canForward: Boolean,
    val canReact: Boolean,
    val canDelete: Boolean,
    val canDeleteForEveryone: Boolean,
    val isWhistle: Boolean,
)

/** The facts of one item that the Info sheet lists. */
data class AttachmentDetails(val size: Long, val mediaType: String, val width: Int?, val height: Int?)

enum class ViewerSheet { MENU, INFO, DELETE, FORWARD }

/**
 * Drives the attachment viewer: one image or video of a conversation, found by its local id in
 * the conversation's messages, which the viewer keeps observing so a download that finishes under
 * it shows the content, and a message deleted under it empties the screen. The pictures and videos
 * of the same message are its other pages; the viewer never pages into another message.
 *
 * A video plays as soon as it can be opened, a download in progress included (the attachments protocol, progressive
 * playback), once per screen: after the player fails, or the app lock releases it under the
 * screen, the control shows it gone and the next start is the user's tap, so a download's
 * progress never reopens a player on its own. The player is released when the screen leaves.
 */
@HiltViewModel
class AttachmentViewerViewModel @Inject constructor(
    private val getChatMessagesUseCase: GetChatMessagesUseCase,
    private val getConversationByIdUseCase: GetConversationByIdUseCase,
    private val downloadAttachmentUseCase: DownloadAttachmentUseCase,
    exportAttachmentUseCase: ExportAttachmentUseCase,
    exportHandoverContracts: ExportHandoverContracts,
    voicePlayback: VoicePlaybackFactory,
    private val openViewOnceUseCase: OpenViewOnceUseCase,
    private val consumeViewOnceUseCase: ConsumeViewOnceUseCase,
    private val deleteMessagesUseCase: DeleteMessagesUseCase,
    private val chatRequests: ViewerChatRequests,
    private val viewOnceCapture: ViewOnceCapture,
    private val observeChatSetupUseCase: ObserveChatSetupUseCase,
    @ApplicationScope private val appScope: CoroutineScope,
    private val navigationHandler: NavigationHandler,
    savedStateHandle: SavedStateHandle,
) : BaseViewModel() {

    val conversationId: String = savedStateHandle.get<String>(ARG_CONVERSATION_ID).orEmpty()
    private val attachmentId: String = savedStateHandle.get<String>(ARG_ATTACHMENT_ID).orEmpty()

    /** Whether the viewer was opened from the conversation itself, so "Show in chat" has nowhere new to go. */
    val fromChat: Boolean = savedStateHandle.get<Boolean>(ARG_FROM_CHAT) ?: false

    private val _uiState = MutableStateFlow(AttachmentViewerUiState())
    val uiState: StateFlow<AttachmentViewerUiState> = _uiState.asStateFlow()

    /** One-shot notices, as string resource ids the screen resolves in the user's locale. */
    private val _transientMessages = MutableSharedFlow<Int>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val transientMessages: SharedFlow<Int> = _transientMessages.asSharedFlow()

    /**
     * "Open with", "Share" and "Save to device" of the item on screen (`docs/protocols/attachments.md`, "On the device"),
     * from the top bar's menu; kept here so a rotation keeps them.
     */
    val attachmentExport = AttachmentExportController(
        scope = viewModelScope,
        exportAttachment = exportAttachmentUseCase,
        contracts = exportHandoverContracts,
        onMessage = { messageRes -> _transientMessages.tryEmit(messageRes) },
    )

    private val playback = voicePlayback.create(
        scope = viewModelScope,
        onPlayback = ::publishPlayback,
        onFailure = { _transientMessages.tryEmit(R.string.attachment_state_unopenable) },
        storedSpeed = null,
        onSpeedChosen = {},
        onEnded = {},
    )

    /** The page on screen; starts as the tapped item and follows the pager. */
    private var selectedId: String = attachmentId

    /** The received view-once message this screen shows, or null for any other item. */
    private var viewOnceMessageId: String? = null

    /** The answer of the one look: null until asked and answered, then whether this screen may show the item. */
    private var viewOnceAllowed: Boolean? = null
    private var viewOnceAsked = false
    private var latestPages: List<AttachmentUi> = emptyList()

    private var muted = false

    /** The videos started on their own already; from then on a start is the user's tap. */
    private val autoStarted = mutableSetOf<String>()

    init {
        if (conversationId.isBlank() || attachmentId.isBlank()) {
            _uiState.update { it.copy(isLoading = false) }
        } else {
            observeItem()
        }
    }

    private fun observeItem() {
        viewModelScope.launch {
            try {
                combine(
                    getConversationByIdUseCase(conversationId),
                    getChatMessagesUseCase.holdingAttachment(conversationId, attachmentId),
                    observeChatSetupUseCase(conversationId),
                ) { conversation, holder, setup ->
                    val ownDid = conversation?.participants?.firstOrNull { it.isCurrentUser }?.userId
                    // Nothing leaves a whistle thread, nor a conversation that has not answered,
                    // and no view-once item ever leaves it, ours included
                    val once = holder != null && holder.viewOnce && !isOwnMessage(holder.senderId, ownDid)
                    val canExport = conversation != null && conversation.type != ConversationType.WHISTLE && holder?.viewOnce != true
                    ShownPages(holder?.pagesUi(ownDid, canExport).orEmpty(), holder?.id.takeIf { once }, holder?.let { viewerMessage(it, conversation, ownDid, takesActions = setup == null) })
                }
                    .distinctUntilChanged()
                    .collect { (all, onceId, message) ->
                        viewOnceMessageId = onceId
                        latestPages = all
                        if (onceId != null) askForTheLook(onceId, all)
                        val pages = shown(all)
                        val index = pages.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 } ?: pages.indexOfFirst { it.id == attachmentId }.coerceAtLeast(0)
                        val item = pages.getOrNull(index)
                        item?.let { selectedId = it.id }
                        _uiState.update {
                            it.copy(item = item, items = pages, index = index, viewOnce = onceId != null, message = message, isLoading = onceId != null && viewOnceAllowed == null && all.any(::isViewable))
                        }
                        if (item == null) playback.stop() else startVideoIfReady(item)
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only: a throwable passed to Logger skips its sanitiser.
                Logger.w(TAG, "Could not observe the attachment: ${e.javaClass.simpleName}")
                _uiState.update { it.copy(isLoading = false) }
            }
        }
    }

    private data class ShownPages(val pages: List<AttachmentUi>, val viewOnceId: String?, val message: ViewerMessage?)

    private fun viewerMessage(holder: Message, conversation: Conversation?, ownDid: String?, takesActions: Boolean): ViewerMessage {
        val own = isOwnMessage(holder.senderId, ownDid)
        val offered = conversation != null && !holder.viewOnce
        // A chat this linked device cannot write in yet offers nothing that would tell the other side
        val acting = conversation.takeIf { takesActions }
        return ViewerMessage(
            id = holder.id,
            sender = conversation?.nicknameOf(holder.senderId) ?: conversation?.participants?.firstOrNull { it.userId == holder.senderId }?.displayName?.ifBlank { null },
            own = own,
            sentAt = holder.timestamp,
            caption = holder.content.takeIf { it.isNotBlank() },
            details = holder.attachments.associate { it.id to AttachmentDetails(it.size, it.sniffedType ?: it.mediaType, it.width, it.height) },
            ownDid = ownDid,
            canReply = offered && acting != null && ForwardRules.acceptsForward(acting),
            canForward = offered && MessageSelectionRules.canForward(listOf(holder), conversation),
            canReact = offered && ReactionRules.canReact(holder, acting),
            canDelete = conversation != null,
            canDeleteForEveryone = MessageSelectionRules.canDeleteForEveryone(listOf(holder), acting) { own },
            isWhistle = conversation?.type == ConversationType.WHISTLE,
        )
    }

    /** The item can be looked at now: a picture that is here, or a video that opens. */
    private fun isViewable(item: AttachmentUi): Boolean = item.contentRef != null || (item.kind == AttachmentKind.VIDEO && AttachmentAction.OPEN in item.actions)

    /** A view-once item stays hidden until the one look has been granted to this screen. */
    private fun shown(pages: List<AttachmentUi>): List<AttachmentUi> = if (viewOnceMessageId != null && viewOnceAllowed != true && pages.any(::isViewable)) emptyList() else pages

    /**
     * Takes the one look once an item can be seen. Asked before anything is drawn, so a second
     * screen, or this one after a kill, is refused and shows nothing. A window that cannot keep
     * the item out of a capture is refused the same way, without taking the look, so the item
     * stays for a screen that can.
     */
    private fun askForTheLook(messageId: String, pages: List<AttachmentUi>) {
        if (viewOnceAsked || pages.none(::isViewable)) return
        viewOnceAsked = true
        if (!viewOnceCapture.excluded) {
            viewOnceAllowed = false
            _uiState.update { it.copy(refusedHere = true) }
            _transientMessages.tryEmit(R.string.attachment_viewer_view_once_capture)
            return
        }
        viewModelScope.launch {
            val granted = try {
                openViewOnceUseCase(messageId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Could not take the view-once look: ${e.javaClass.simpleName}")
                false
            }
            viewOnceAllowed = granted
            val pages = shown(latestPages)
            val index = pages.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 } ?: 0
            val item = pages.getOrNull(index)
            _uiState.update { it.copy(item = item, items = pages, index = index, isLoading = false) }
            if (item != null) startVideoIfReady(item)
        }
    }

    /**
     * Closes the look out: the item, its file and its picture are deleted. Called when the screen
     * leaves, from the application scope so the screen going away does not cancel it.
     */
    private fun consumeIfOpened() {
        val id = viewOnceMessageId?.takeIf { viewOnceAllowed == true } ?: return
        viewOnceAllowed = false
        appScope.launch {
            try {
                consumeViewOnceUseCase(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Could not consume the view-once item: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * The viewer left the foreground while it showed a view-once item: the look is over, so the
     * item is deleted and the screen closes. A rotation is not that, and the screen says so.
     */
    fun onStopped() {
        if (viewOnceMessageId == null || viewOnceAllowed != true) return
        playback.stop()
        consumeIfOpened()
        navigationHandler.navigateUp()
    }

    /**
     * The pages of the message that holds [attachmentId]: its pictures and videos as its bubble
     * draws them, in message order; null when the item is not in this message. An item that is not
     * one of those, which no route leads here with, is a page of its own.
     */
    private fun Message.pagesUi(ownDid: String?, canExport: Boolean): List<AttachmentUi>? {
        if (attachments.none { it.id == attachmentId }) return null
        val own = isOwnMessage(senderId, ownDid)
        val all = attachments.map { it.toAttachmentUi(id, own, status, canExport) }
        val visual = all.filter { it.isVisual }
        return if (visual.any { it.id == attachmentId }) visual else all.filter { it.id == attachmentId }
    }

    /**
     * Where the player stands, with the video for the surface: both come from the control,
     * so a player it closed, after an error or the lock, leaves the state as well.
     */
    private fun publishPlayback(state: PlaybackUi?) {
        _uiState.update { it.copy(playback = state, video = playback.video) }
    }

    /**
     * A video that can be opened plays at once, once per screen. The player is kept across state
     * changes of the item; one that failed or was released is not reopened by the item's next
     * progress write, which would restart the video behind the user's back.
     */
    private fun startVideoIfReady(item: AttachmentUi) {
        if (item.id in autoStarted || item.kind != AttachmentKind.VIDEO || AttachmentAction.OPEN !in item.actions) return
        autoStarted += item.id
        playback.toggle(item.id, AttachmentKind.VIDEO, item.durationMs)
    }

    /**
     * The pager settled on [index]: that page's item is the one on screen, so the player of the
     * page left is closed, and a video that is here starts at once, as it does on arrival.
     */
    fun onPageSelected(index: Int) {
        val target = _uiState.value.items.getOrNull(index) ?: return
        if (target.id == selectedId) return
        selectedId = target.id
        playback.stop()
        autoStarted -= target.id
        _uiState.update { it.copy(item = target, index = index) }
        startVideoIfReady(target)
    }

    /** Play or pause the video, or open it again after it failed or the lock released it. */
    fun onTogglePlayback() {
        val item = _uiState.value.item ?: return
        if (item.kind != AttachmentKind.VIDEO) return
        playback.toggle(item.id, AttachmentKind.VIDEO, item.durationMs)
    }

    /** Moves the video on screen to [fraction] of its length, from a click on the progress bar. */
    fun onSeek(fraction: Float) {
        val item = _uiState.value.item ?: return
        if (item.kind != AttachmentKind.VIDEO) return
        playback.seekTo(item.id, AttachmentKind.VIDEO, item.durationMs, fraction)
    }

    /** Moves the video on screen by [deltaMs] from where it is, from the arrow keys. */
    fun onSeekBy(deltaMs: Long) {
        val state = _uiState.value
        val item = state.item?.takeIf { it.kind == AttachmentKind.VIDEO } ?: return
        val playing = state.playback?.takeIf { it.attachmentId == item.id } ?: return
        if (playing.durationMs <= 0L) return
        onSeek(((playing.positionMs + deltaMs).toDouble() / playing.durationMs).toFloat())
    }

    /** Silences the video on screen, or brings its sound back, from the M key. */
    fun onToggleMute() {
        muted = !muted
        playback.setMuted(muted)
        _uiState.update { it.copy(muted = muted) }
    }

    /**
     * The page the user acted on: [itemId] when the screen names it, since a tap during the settle
     * of a swipe lands on the page that is coming in, not the one still marked as on screen.
     */
    private fun actedOn(itemId: String?): AttachmentUi? = _uiState.value.let { state ->
        itemId?.let { id -> state.items.firstOrNull { it.id == id } } ?: state.item
    }

    /** Fetch an item that is not here yet, from the viewer's own Download control. */
    fun onDownload(itemId: String? = null) {
        val item = actedOn(itemId) ?: return
        if (AttachmentAction.DOWNLOAD !in item.actions) return
        launchWithErrorHandling {
            if (!downloadAttachmentUseCase(DownloadAttachmentParams(item.id))) {
                Logger.d(TAG, "Attachment not handed to the download job")
            }
        }
    }

    /** The overflow menu's Share: the item on screen goes to the system share sheet, through the export controller's copy and its clean-up. */
    fun onShare(itemId: String? = null) {
        onSheetDismissed()
        export(itemId, ExportAction.SHARE)
    }

    /** The overflow menu's Save: the item on screen goes to a document the user picks. */
    fun onSave(itemId: String? = null) {
        onSheetDismissed()
        export(itemId, ExportAction.SAVE)
    }

    /** The overflow menu's "Open with…": the item on screen goes to another app the user picks. */
    fun onOpenWith(itemId: String? = null) {
        onSheetDismissed()
        export(itemId, ExportAction.OPEN_WITH)
    }

    private fun export(itemId: String?, action: ExportAction) {
        if (viewOnceMessageId != null) return
        val item = actedOn(itemId) ?: return
        attachmentExport.open(item, action)
    }

    fun onMenuClick() = showSheet(ViewerSheet.MENU)

    fun onInfoClick() = showSheet(ViewerSheet.INFO)

    fun onDeleteClick() = showSheet(ViewerSheet.DELETE)

    fun onForwardClick() = showSheet(ViewerSheet.FORWARD)

    fun onSheetDismissed() = _uiState.update { it.copy(sheet = null) }

    private fun showSheet(sheet: ViewerSheet) {
        if (viewOnceMessageId != null) return
        _uiState.update { it.copy(sheet = sheet) }
    }

    /** The chat takes over with the reply set to this message, the viewer replaced by it. */
    fun onReplyClick() = handOverToChat(ViewerChatAction.REPLY)

    /** The chat opens scrolled to this message. */
    fun onShowInChat() = handOverToChat(ViewerChatAction.SHOW)

    private fun handOverToChat(action: ViewerChatAction) {
        val messageId = _uiState.value.message?.id ?: return
        onSheetDismissed()
        playback.stop()
        consumeIfOpened()
        chatRequests.post(ViewerChatRequest(conversationId, messageId, action))
        navigationHandler.returnToChat(Destinations.chatRoute(conversationId), Destinations.ATTACHMENT_VIEWER_ROUTE)
    }

    fun onAllMedia() {
        onSheetDismissed()
        playback.stop()
        navigationHandler.navigate(Destinations.conversationMediaRoute(conversationId)) { launchSingleTop = true }
    }

    fun onForwarded() {
        onSheetDismissed()
        _transientMessages.tryEmit(R.string.forward_started)
    }

    fun onDeleteForMe() = delete { ids ->
        val kept = deleteMessagesUseCase.forMe(conversationId, ids).kept > 0
        if (kept) _transientMessages.tryEmit(R.string.message_delete_kept)
        !kept
    }

    fun onDeleteForEveryone() = delete { ids ->
        val refused = deleteMessagesUseCase.forEveryone(conversationId, ids) == 0
        if (refused) _transientMessages.tryEmit(R.string.message_delete_everyone_refused)
        !refused
    }

    /** Runs [action] on this message; the viewer closes once the message is gone. */
    private fun delete(action: suspend (List<String>) -> Boolean) {
        val messageId = _uiState.value.message?.id ?: return
        onSheetDismissed()
        viewModelScope.launch {
            try {
                if (action(listOf(messageId))) navigateBack()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Delete from the viewer failed: ${e.javaClass.simpleName}")
                _transientMessages.tryEmit(R.string.message_delete_everyone_refused)
            }
        }
    }

    /** Ends a look before leaving, so the stop that follows does not close the screen below. */
    fun navigateBack() {
        playback.stop()
        consumeIfOpened()
        navigationHandler.navigateUp()
    }

    /** Closes the video's player with the screen. Public so a test can leave the screen. */
    public override fun onCleared() {
        super.onCleared()
        playback.stop()
        consumeIfOpened()
    }

    companion object {
        private const val TAG = "AttachmentViewer"

        const val ARG_CONVERSATION_ID = "conversationId"
        const val ARG_ATTACHMENT_ID = "attachmentId"
        const val ARG_FROM_CHAT = "fromChat"
    }
}
