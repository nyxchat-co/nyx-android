package com.nyx.nyxchat.ui.media

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.di.DefaultDispatcher
import com.nyx.nyxchat.domain.attachment.model.ConversationMediaPage
import com.nyx.nyxchat.domain.attachment.usecase.CancelAttachmentDownloadUseCase
import com.nyx.nyxchat.domain.attachment.usecase.DownloadAttachmentParams
import com.nyx.nyxchat.domain.attachment.usecase.DownloadAttachmentUseCase
import com.nyx.nyxchat.domain.attachment.usecase.ExportAttachmentUseCase
import com.nyx.nyxchat.domain.attachment.usecase.ObserveConversationMediaUseCase
import com.nyx.nyxchat.domain.chat.usecase.GetConversationByIdUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.tor.usecase.ObserveTorForAllUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.chat.AttachmentAction
import com.nyx.nyxchat.ui.chat.AttachmentExportController
import com.nyx.nyxchat.ui.chat.AttachmentUi
import com.nyx.nyxchat.ui.chat.ExportHandoverContracts
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Drives a conversation's "Media, links and files" screen: three lists of the conversation's
 * own messages, newest first, each a window that grows by a page when the user scrolls to its end.
 *
 * A tab is read when it is first chosen and kept up to date while the screen is open: a download
 * that lands changes its tile, a message that expires or is deleted leaves the list. What a tab
 * lists comes from the database alone, by the conversation's id, so a hidden conversation is
 * reached only through its own chat, which opened this screen; nothing is fetched for a link.
 *
 * A tap goes where the same tap goes in the chat: the viewer for a picture or a video that is here,
 * the download for an item that is not (what the user starts by a tap, over the automatic
 * downloads' rules), the export menu for a file ([attachmentExport], which a whistle thread never
 * offers). A link opens in the screen, which asks first in a whistle thread ([linkTapOf]).
 */
@HiltViewModel
class ConversationMediaViewModel @Inject constructor(
    private val getConversationByIdUseCase: GetConversationByIdUseCase,
    private val observeConversationMediaUseCase: ObserveConversationMediaUseCase,
    private val downloadAttachmentUseCase: DownloadAttachmentUseCase,
    private val cancelAttachmentDownloadUseCase: CancelAttachmentDownloadUseCase,
    exportAttachmentUseCase: ExportAttachmentUseCase,
    exportHandoverContracts: ExportHandoverContracts,
    private val navigationHandler: NavigationHandler,
    observeTorForAllUseCase: ObserveTorForAllUseCase,
    @DefaultDispatcher private val mappingDispatcher: CoroutineDispatcher,
    savedStateHandle: SavedStateHandle,
) : BaseViewModel() {

    private val conversationId: String = savedStateHandle.get<String>(ARG_CONVERSATION_ID).orEmpty()

    private val _uiState = MutableStateFlow(ConversationMediaUiState())
    val uiState: StateFlow<ConversationMediaUiState> = _uiState.asStateFlow()

    /** One-shot notices, as string resource ids the screen resolves in the user's locale. */
    private val _transientMessages = MutableSharedFlow<Int>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val transientMessages: SharedFlow<Int> = _transientMessages.asSharedFlow()

    /**
     * "Open with", "Share" and "Save to device" of a file or a picture here (`docs/protocols/attachments.md`, "On the device"),
     * kept here so a rotation keeps them. Its refusals and its "Saved" go out as
     * [transientMessages].
     */
    val attachmentExport = AttachmentExportController(
        scope = viewModelScope,
        exportAttachment = exportAttachmentUseCase,
        contracts = exportHandoverContracts,
        onMessage = { messageRes -> _transientMessages.tryEmit(messageRes) },
    )

    /** How many rows each tab asks for; grown by a page at a time. */
    private val windows = MediaTab.entries.associateWith { MutableStateFlow(pageSize(it)) }

    /** How many rows each tab's last page held ([TabContent.rowsRead]): a window is full when it holds as many as it asked for. */
    private val loaded = MediaTab.entries.associateWith { 0 }.toMutableMap()

    private val started = mutableSetOf<MediaTab>()
    private val conversation = MutableStateFlow<Conversation?>(null)

    init {
        observeTorForAllUseCase().onEach { on -> _uiState.update { it.copy(torForAll = on) } }.launchIn(viewModelScope)
        if (conversationId.isBlank()) {
            _uiState.update { it.copy(media = it.media.copy(isLoading = false), links = it.links.copy(isLoading = false), files = it.files.copy(isLoading = false)) }
        } else {
            observeConversation()
            start(MediaTab.MEDIA)
        }
    }

    private fun observeConversation() {
        viewModelScope.launch {
            var seen = false
            try {
                getConversationByIdUseCase(conversationId).collect { found ->
                    conversation.value = found
                    seen = seen || found != null
                    // A conversation deleted while the screen is open takes the screen with it
                    _uiState.update { it.copy(conversation = found, isGone = seen && found == null) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only: a throwable passed to Logger skips its sanitiser.
                Logger.w(TAG, "Could not observe the conversation: ${e.javaClass.simpleName}")
            }
        }
    }

    /** Reads [tab]'s first page, once, and keeps it up to date. */
    private fun start(tab: MediaTab) {
        if (!started.add(tab)) return
        val limit = windows.getValue(tab)
        viewModelScope.launch {
            try {
                when (tab) {
                    MediaTab.MEDIA -> contentOf(observeConversationMediaUseCase.media(conversationId, limit)) { c, item -> listOf(item.toEntry(c)) }
                        .collect { content ->
                            loaded[tab] = content.rowsRead
                            _uiState.update { it.copy(media = content) }
                        }
                    MediaTab.FILES -> contentOf(observeConversationMediaUseCase.files(conversationId, limit)) { c, item -> listOf(item.toEntry(c)) }
                        .collect { content ->
                            loaded[tab] = content.rowsRead
                            _uiState.update { it.copy(files = content) }
                        }
                    MediaTab.LINKS -> contentOf(observeConversationMediaUseCase.linkMessages(conversationId, limit)) { c, message -> linkEntriesOf(message, c?.type == ConversationType.WHISTLE) }
                        .collect { content ->
                            loaded[tab] = content.rowsRead
                            _uiState.update { it.copy(links = content) }
                        }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only: a throwable passed to Logger skips its sanitiser.
                Logger.w(TAG, "Could not read the $tab tab: ${e.javaClass.simpleName}")
                _uiState.update { state -> state.withLoaded(tab) }
            }
        }
    }

    /**
     * [pages] as the rows a tab draws: each row of a page turned into zero or more entries by
     * [entriesOf], on [mappingDispatcher] (the link detector's regex runs over every message of the
     * window, and each re-read of the window would run it on the main thread). A page equal to the
     * one before is not mapped again, as when the database re-reads the window for a write elsewhere.
     */
    private fun <R, T> contentOf(
        pages: Flow<ConversationMediaPage<R>>,
        entriesOf: (Conversation?, R) -> List<T>,
    ): Flow<TabContent<T>> = combine(conversation, pages.distinctUntilChanged()) { c, page ->
        TabContent(
            items = page.items.flatMap { row -> entriesOf(c, row) },
            isLoading = false,
            hasMore = page.hasMore,
            rowsRead = page.items.size,
        )
    }.flowOn(mappingDispatcher)

    private fun ConversationMediaUiState.withLoaded(tab: MediaTab): ConversationMediaUiState = when (tab) {
        MediaTab.MEDIA -> copy(media = media.copy(isLoading = false))
        MediaTab.LINKS -> copy(links = links.copy(isLoading = false))
        MediaTab.FILES -> copy(files = files.copy(isLoading = false))
    }

    /** A tap on a tab. Its first page is read the first time it is chosen. */
    fun onTabSelected(tab: MediaTab) {
        _uiState.update { it.copy(tab = tab) }
        if (conversationId.isNotBlank()) start(tab)
    }

    /**
     * The list of [tab] reached its last rows: the next page is asked for, once. A window that is
     * not full has nothing more to give, and one that was just grown is not grown again before its
     * rows arrive.
     */
    fun onLoadMore(tab: MediaTab) {
        val content = _uiState.value.contentOf(tab)
        val window = windows.getValue(tab)
        if (content.isLoading || !content.hasMore || loaded.getValue(tab) < window.value) return
        window.update { it + pageSize(tab) }
    }

    private fun ConversationMediaUiState.contentOf(tab: MediaTab): TabContent<*> = when (tab) {
        MediaTab.MEDIA -> media
        MediaTab.LINKS -> links
        MediaTab.FILES -> files
    }

    /**
     * A tap on a tile, or on the control inside it. Each action goes where the chat sends it: the
     * download and its stop to the transfer layer, a picture or a video to the viewer, the export
     * menu to [attachmentExport]. A send's Cancel and Retry, and a voice note's Play, are the chat's.
     */
    fun onAttachmentAction(item: AttachmentUi, action: AttachmentAction) {
        when (action) {
            AttachmentAction.DOWNLOAD -> download(item.id)
            AttachmentAction.CANCEL_DOWNLOAD -> cancelDownload(item.id)
            AttachmentAction.OPEN -> openViewer(item.id)
            AttachmentAction.EXPORT -> attachmentExport.open(item)
            AttachmentAction.CANCEL, AttachmentAction.RETRY, AttachmentAction.PLAY -> Unit
        }
    }

    /**
     * A tap on a file card: the download for a file that is not here, the export menu for one that
     * is and may leave the app; nothing for the rest (a whistle thread's file, one still moving).
     */
    fun onFileClicked(item: AttachmentUi) {
        when {
            AttachmentAction.DOWNLOAD in item.actions -> onAttachmentAction(item, AttachmentAction.DOWNLOAD)
            AttachmentAction.EXPORT in item.actions -> onAttachmentAction(item, AttachmentAction.EXPORT)
        }
    }

    private fun download(attachmentId: String) {
        if (attachmentId.isBlank()) return
        launchWithErrorHandling {
            if (!downloadAttachmentUseCase(DownloadAttachmentParams(attachmentId))) {
                Logger.d(TAG, "Attachment not handed to the download job")
            }
        }
    }

    private fun cancelDownload(attachmentId: String) {
        if (attachmentId.isBlank()) return
        launchWithErrorHandling {
            if (!cancelAttachmentDownloadUseCase(attachmentId)) {
                Logger.d(TAG, "Attachment download not stopped: no longer downloading")
            }
        }
    }

    /** Opens the viewer on a picture or a video of this conversation; it pages through that message's pictures and videos. */
    private fun openViewer(attachmentId: String) {
        if (attachmentId.isBlank() || conversationId.isBlank()) return
        navigationHandler.navigate(Destinations.attachmentViewerRoute(conversationId, attachmentId, fromChat = false)) {
            launchSingleTop = true
        }
    }

    fun onBack() {
        navigationHandler.navigateUp()
    }

    companion object {
        private const val TAG = "ConversationMedia"

        const val ARG_CONVERSATION_ID = "conversationId"

        /** Rows asked for by a first page and by each page after it: 3 columns of the grid by 20 rows. */
        const val MEDIA_PAGE = 60

        /** Rows of a file list; a link list counts the messages it reads links out of. */
        const val LIST_PAGE = 40

        private fun pageSize(tab: MediaTab): Int = if (tab == MediaTab.MEDIA) MEDIA_PAGE else LIST_PAGE
    }
}
