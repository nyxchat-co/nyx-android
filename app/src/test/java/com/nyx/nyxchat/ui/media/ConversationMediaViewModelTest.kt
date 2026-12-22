package com.nyx.nyxchat.ui.media

import androidx.lifecycle.SavedStateHandle
import com.nyx.nyxchat.domain.attachment.model.Attachment
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.ConversationMediaItem
import com.nyx.nyxchat.domain.attachment.model.ConversationMediaPage
import com.nyx.nyxchat.domain.attachment.model.ExportAttachmentRequest
import com.nyx.nyxchat.domain.attachment.model.LinkMessage
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.attachment.repository.ConversationMediaRepository
import com.nyx.nyxchat.domain.attachment.usecase.CancelAttachmentDownloadUseCase
import com.nyx.nyxchat.domain.attachment.usecase.DownloadAttachmentParams
import com.nyx.nyxchat.domain.attachment.usecase.DownloadAttachmentUseCase
import com.nyx.nyxchat.domain.attachment.usecase.ExportAttachmentUseCase
import com.nyx.nyxchat.domain.attachment.usecase.ObserveConversationMediaUseCase
import com.nyx.nyxchat.domain.chat.usecase.GetConversationByIdUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.LinkPreview
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.domain.tor.usecase.ObserveTorForAllUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.chat.AttachmentAction
import com.nyx.nyxchat.ui.chat.ExportHandoverContracts
import com.nyx.nyxchat.ui.error.ErrorHandler
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * A conversation's media screen: what each tab holds as the user chooses it, that a row that
 * expires or is deleted while the screen is open leaves its tab, how a window grows, and where each
 * tap goes, whistle rules included. The use case under it is the real one, over a fake repository
 * that filters by the clock as the database does.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ConversationMediaViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val getConversationByIdUseCase: GetConversationByIdUseCase = mock()
    private val downloadAttachmentUseCase: DownloadAttachmentUseCase = mock()
    private val cancelAttachmentDownloadUseCase: CancelAttachmentDownloadUseCase = mock()
    private val exportAttachmentUseCase: ExportAttachmentUseCase = mock()
    private val navigationHandler: NavigationHandler = mock()
    private val errorHandler: ErrorHandler = mock()
    private val repository = FakeRepository()
    private val conversation = MutableStateFlow<Conversation?>(conversation())

    private suspend fun TestScope.viewModel(
        conversationId: String = CONVERSATION,
        mappingDispatcher: CoroutineDispatcher = StandardTestDispatcher(testScheduler),
        torForAll: Boolean = false,
    ): ConversationMediaViewModel {
        whenever(getConversationByIdUseCase(any())).thenReturn(conversation)
        val clock = StorageClock { START + testScheduler.currentTime }
        return ConversationMediaViewModel(
            getConversationByIdUseCase,
            ObserveConversationMediaUseCase(repository, clock),
            downloadAttachmentUseCase,
            cancelAttachmentDownloadUseCase,
            exportAttachmentUseCase,
            ExportHandoverContracts(handover = mock()),
            navigationHandler,
            ObserveTorForAllUseCase(mock<com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository> { on { this.torForAll } doReturn flowOf(torForAll) }),
            mappingDispatcher,
            SavedStateHandle(mapOf(ConversationMediaViewModel.ARG_CONVERSATION_ID to conversationId)),
        ).apply { globalErrorHandler = errorHandler }
    }

    @Test
    fun `should open on the media tab, read only that tab, and list its items newest first`() = runTest {
        // Given
        repository.items.value = listOf(media("new", timestamp = 3), media("old", timestamp = 1))
        repository.files.value = listOf(media("a-file", AttachmentKind.FILE, "application/pdf"))
        val viewModel = viewModel()
        assertTrue(viewModel.uiState.value.media.isLoading)

        // When
        advanceUntilIdle()

        // Then
        val state = viewModel.uiState.value
        assertEquals(MediaTab.MEDIA, state.tab)
        assertFalse(state.media.isLoading)
        assertEquals(listOf("new", "old"), state.media.items.map { it.item.id })
        assertTrue("the Files and Links tabs wait to be chosen", state.files.isLoading && state.links.isLoading)
        assertEquals(listOf("media"), repository.requests.map { it.kind }.distinct())
    }

    @Test
    fun `should read the files tab when it is chosen, with its name, size and date`() = runTest {
        // Given
        repository.files.value = listOf(media("doc", AttachmentKind.FILE, "application/pdf", name = "report.pdf", size = 2_048, timestamp = 9_000))
        val viewModel = viewModel()
        advanceUntilIdle()

        // When
        viewModel.onTabSelected(MediaTab.FILES)
        advanceUntilIdle()

        // Then
        val state = viewModel.uiState.value
        assertEquals(MediaTab.FILES, state.tab)
        val entry = state.files.items.single()
        assertEquals("report.pdf", entry.item.name)
        assertEquals(2_048L, entry.item.size)
        assertEquals(9_000L, entry.timestamp)
        assertEquals(AttachmentKind.FILE, entry.item.kind)
    }

    @Test
    fun `should read the links out of the text of each message, with its stored preview, and fetch nothing`() = runTest {
        // Given
        val preview = LinkPreview(url = "https://example.com/a", title = "Example", description = "About it", thumb = null, hasThumb = true)
        repository.links.value = listOf(
            LinkMessage("m2", "two: https://example.com/a and example.org/x.", timestamp = 2_000, preview = preview),
            LinkMessage("m1", "see https://news.example/story", timestamp = 1_000),
        )
        val viewModel = viewModel()
        advanceUntilIdle()

        // When
        viewModel.onTabSelected(MediaTab.LINKS)
        advanceUntilIdle()

        // Then
        val links = viewModel.uiState.value.links.items
        assertEquals(listOf("https://example.com/a", "https://example.org/x", "https://news.example/story"), links.map { it.url })
        assertEquals(listOf("m2", "m2", "m1"), links.map { it.messageId })
        assertEquals("Example", links[0].title)
        assertEquals("About it", links[0].description)
        assertTrue(links[0].hasThumb)
        assertNull("only the link the preview names carries it", links[1].title)
        assertFalse(links[1].hasThumb)
        assertEquals("example.com", links[0].host)
        assertEquals(listOf(2_000L, 2_000L, 1_000L), links.map { it.timestamp })
    }

    @Test
    fun `should leave out of the links what is not a link, and a message with none`() = runTest {
        // Given
        repository.links.value = listOf(
            LinkMessage("m3", "mail me at ana@example.com", timestamp = 3),
            LinkMessage("m2", "version 1.2.3 is out", timestamp = 2),
            LinkMessage("m1", "https://example.com/a https://example.com/a", timestamp = 1),
        )
        val viewModel = viewModel()
        viewModel.onTabSelected(MediaTab.LINKS)
        advanceUntilIdle()

        // When / Then
        assertEquals(listOf("m1"), viewModel.uiState.value.links.items.map { it.messageId })
    }

    @Test
    fun `should list the domain of a link in a whistle thread and none of the stored preview`() = runTest {
        // Given
        conversation.value = conversation(type = ConversationType.WHISTLE)
        val preview = LinkPreview(url = "https://example.com/a", title = "Example", description = "About it", thumb = null, hasThumb = true)
        repository.links.value = listOf(LinkMessage("m1", "https://example.com/a", timestamp = 1, preview = preview))
        val viewModel = viewModel()
        viewModel.onTabSelected(MediaTab.LINKS)
        advanceUntilIdle()

        // When
        val link = viewModel.uiState.value.links.items.single()

        // Then
        assertEquals("example.com", link.host)
        assertNull(link.title)
        assertNull(link.description)
        assertFalse(link.hasThumb)
        assertTrue(viewModel.uiState.value.confirmsLinks)
    }

    @Test
    fun `should ask before a link opens until the conversation is known to be no whistle`() = runTest {
        // Given
        conversation.value = null
        val viewModel = viewModel()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.confirmsLinks)

        // When
        conversation.value = conversation()
        advanceUntilIdle()

        // Then
        assertFalse(viewModel.uiState.value.confirmsLinks)
    }

    @Test
    fun `should ask before a link opens in a direct chat while Tor is on for all chats`() = runTest {
        val viewModel = viewModel(torForAll = true)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.confirmsLinks)
    }

    @Test
    fun `should show an item that is not here with its state and the download it offers`() = runTest {
        // Given
        repository.items.value = listOf(media("remote", state = TransferState.REMOTE, size = 5_000), media("coming", state = TransferState.DOWNLOADING, transferred = 2_500, size = 5_000), media("gone", state = TransferState.EXPIRED))
        val viewModel = viewModel()
        advanceUntilIdle()

        // When
        val byId = viewModel.uiState.value.media.items.associate { it.item.id to it.item }

        // Then
        assertEquals(TransferState.REMOTE, byId.getValue("remote").state)
        assertTrue(AttachmentAction.DOWNLOAD in byId.getValue("remote").actions)
        assertEquals(0.5f, byId.getValue("coming").progress)
        assertTrue(AttachmentAction.CANCEL_DOWNLOAD in byId.getValue("coming").actions)
        assertEquals(TransferState.EXPIRED, byId.getValue("gone").state)
        assertTrue(byId.getValue("gone").actions.isEmpty())
    }

    @Test
    fun `should tell our own items from received ones by our DID in this conversation`() = runTest {
        // Given
        repository.items.value = listOf(media("mine", sender = OWN_DID), media("theirs", sender = PEER_DID))
        val viewModel = viewModel()
        advanceUntilIdle()

        // When
        val byId = viewModel.uiState.value.media.items.associate { it.item.id to it.item.isOwn }

        // Then
        assertEquals(mapOf("mine" to true, "theirs" to false), byId)
    }

    @Test
    fun `should drop an item when its message's time runs out while the screen is open`() = runTest {
        // Given
        repository.items.value = listOf(media("keeps", timestamp = 2), media("goes", timestamp = 1, expiresAt = START + 30_000))
        val viewModel = viewModel()
        runCurrent()
        assertEquals(listOf("keeps", "goes"), viewModel.uiState.value.media.items.map { it.item.id })

        // When: virtual time is walked, since advanceUntilIdle would run the clock past the time
        advanceTimeBy(29_999)
        runCurrent()
        assertEquals(2, viewModel.uiState.value.media.items.size)
        advanceTimeBy(1)
        runCurrent()

        // Then
        assertEquals(listOf("keeps"), viewModel.uiState.value.media.items.map { it.item.id })
    }

    @Test
    fun `should drop an item, a file and a link when their message is deleted while the screen is open`() = runTest {
        // Given
        repository.items.value = listOf(media("photo"))
        repository.files.value = listOf(media("doc", AttachmentKind.FILE, "application/pdf"))
        repository.links.value = listOf(LinkMessage("m", "https://example.com", timestamp = 1))
        val viewModel = viewModel()
        viewModel.onTabSelected(MediaTab.FILES)
        viewModel.onTabSelected(MediaTab.LINKS)
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.media.items.size + viewModel.uiState.value.files.items.size + viewModel.uiState.value.links.items.size - 2)

        // When
        repository.items.value = emptyList()
        repository.files.value = emptyList()
        repository.links.value = emptyList()
        advanceUntilIdle()

        // Then
        val state = viewModel.uiState.value
        assertTrue(state.media.items.isEmpty() && state.files.items.isEmpty() && state.links.items.isEmpty())
        assertFalse(state.media.isLoading || state.files.isLoading || state.links.isLoading)
    }

    @Test
    fun `should grow a window by a page only when it is full and has more, once until the rows arrive`() = runTest {
        // Given
        repository.items.value = (1..150).map { media("i$it", timestamp = 1_000L - it) }
        val viewModel = viewModel()
        advanceUntilIdle()
        assertEquals(60, viewModel.uiState.value.media.items.size)
        assertTrue(viewModel.uiState.value.media.hasMore)

        // When: a second ask before the rows arrive changes nothing
        viewModel.onLoadMore(MediaTab.MEDIA)
        viewModel.onLoadMore(MediaTab.MEDIA)
        advanceUntilIdle()

        // Then
        assertEquals(120, viewModel.uiState.value.media.items.size)
        assertEquals(listOf(60, 120), repository.requests.filter { it.kind == "media" }.map { it.limit })

        // When
        viewModel.onLoadMore(MediaTab.MEDIA)
        advanceUntilIdle()

        // Then: the end
        assertEquals(150, viewModel.uiState.value.media.items.size)
        assertFalse(viewModel.uiState.value.media.hasMore)
        viewModel.onLoadMore(MediaTab.MEDIA)
        advanceUntilIdle()
        assertEquals(listOf(60, 120, 180), repository.requests.filter { it.kind == "media" }.map { it.limit })
    }

    @Test
    fun `should keep reading older messages for a link when a larger window finds none, until one turns up`() = runTest {
        // Given: 80 messages with no link, and the only link behind them
        repository.links.value = (1..80).map { LinkMessage("n$it", "see you at 5.", timestamp = 10_000L - it) } + LinkMessage("old", "https://example.com/old", timestamp = 1)
        val viewModel = viewModel()
        viewModel.onTabSelected(MediaTab.LINKS)
        advanceUntilIdle()
        val first = viewModel.uiState.value.links
        assertTrue(first.items.isEmpty() && first.hasMore && !first.isLoading)
        assertEquals(40, first.rowsRead)

        // When: the window grows and finds no link either
        viewModel.onLoadMore(MediaTab.LINKS)
        advanceUntilIdle()

        // Then: the state is not the one before, so the screen asks again
        val second = viewModel.uiState.value.links
        assertTrue(second.items.isEmpty() && second.hasMore)
        assertEquals(80, second.rowsRead)
        assertNotEquals(first, second)

        // When
        viewModel.onLoadMore(MediaTab.LINKS)
        advanceUntilIdle()

        // Then
        val third = viewModel.uiState.value.links
        assertEquals(listOf("https://example.com/old"), third.items.map { it.url })
        assertFalse(third.hasMore)
        assertEquals(81, third.rowsRead)
        assertEquals(listOf(40, 80, 120), repository.requests.filter { it.kind == "links" }.map { it.limit })
    }

    @Test
    fun `should map the rows on the injected dispatcher and not on the main one`() = runTest {
        // Given
        repository.items.value = listOf(media("photo"))
        repository.links.value = listOf(LinkMessage("m1", "https://example.com/a", timestamp = 1))
        val mapping = StandardTestDispatcher(TestCoroutineScheduler())
        val viewModel = viewModel(mappingDispatcher = mapping)
        viewModel.onTabSelected(MediaTab.LINKS)

        // When: the main dispatcher runs everything it has
        runCurrent()

        // Then: nothing was mapped, so nothing was shown
        assertTrue(viewModel.uiState.value.media.isLoading && viewModel.uiState.value.links.isLoading)

        // When: the mapping dispatcher runs, and its result is handed back to the main one
        mapping.scheduler.advanceUntilIdle()
        runCurrent()

        // Then
        assertEquals(listOf("photo"), viewModel.uiState.value.media.items.map { it.item.id })
        assertEquals(listOf("https://example.com/a"), viewModel.uiState.value.links.items.map { it.url })
    }

    @Test
    fun `should ask for nothing more of a tab that has no more or has not loaded`() = runTest {
        // Given
        repository.items.value = listOf(media("only"))
        val viewModel = viewModel()

        // When: before the first page, and after a page that holds it all
        viewModel.onLoadMore(MediaTab.MEDIA)
        advanceUntilIdle()
        viewModel.onLoadMore(MediaTab.MEDIA)
        viewModel.onLoadMore(MediaTab.LINKS)
        advanceUntilIdle()

        // Then
        assertEquals(listOf(60), repository.requests.filter { it.kind == "media" }.map { it.limit })
        assertTrue("an unchosen tab is not read", repository.requests.none { it.kind == "links" })
    }

    @Test
    fun `should open the viewer of this conversation on a picture or a video that is here`() = runTest {
        // Given
        repository.items.value = listOf(media("photo"))
        val viewModel = viewModel()
        advanceUntilIdle()
        val item = viewModel.uiState.value.media.items.single().item

        // When
        viewModel.onAttachmentAction(item, AttachmentAction.OPEN)

        // Then
        verify(navigationHandler).navigate(eq(Destinations.attachmentViewerRoute(CONVERSATION, "photo", fromChat = false)), any())
    }

    @Test
    fun `should download a remote item on a tap and stop a download on its ring`() = runTest {
        // Given
        whenever(downloadAttachmentUseCase(DownloadAttachmentParams("remote"))).thenReturn(true)
        whenever(cancelAttachmentDownloadUseCase("coming")).thenReturn(true)
        repository.items.value = listOf(media("remote", state = TransferState.REMOTE), media("coming", state = TransferState.DOWNLOADING, transferred = 1))
        val viewModel = viewModel()
        advanceUntilIdle()
        val byId = viewModel.uiState.value.media.items.associate { it.item.id to it.item }

        // When
        viewModel.onAttachmentAction(byId.getValue("remote"), AttachmentAction.DOWNLOAD)
        viewModel.onAttachmentAction(byId.getValue("coming"), AttachmentAction.CANCEL_DOWNLOAD)
        advanceUntilIdle()

        // Then
        verify(downloadAttachmentUseCase).invoke(DownloadAttachmentParams("remote"))
        verify(cancelAttachmentDownloadUseCase).invoke("coming")
    }

    @Test
    fun `should raise the export menu of a file that is here, in a direct chat`() = runTest {
        // Given
        repository.files.value = listOf(media("doc", AttachmentKind.FILE, "application/pdf", name = "report.pdf"))
        val viewModel = viewModel()
        viewModel.onTabSelected(MediaTab.FILES)
        advanceUntilIdle()
        val item = viewModel.uiState.value.files.items.single().item
        assertTrue(AttachmentAction.EXPORT in item.actions)

        // When
        viewModel.onFileClicked(item)
        advanceUntilIdle()

        // Then
        verify(exportAttachmentUseCase).invoke(ExportAttachmentRequest.Options("doc"))
    }

    @Test
    fun `should download a file that is not here on a tap on its card`() = runTest {
        // Given
        whenever(downloadAttachmentUseCase(DownloadAttachmentParams("doc"))).thenReturn(true)
        repository.files.value = listOf(media("doc", AttachmentKind.FILE, "application/pdf", state = TransferState.REMOTE))
        val viewModel = viewModel()
        viewModel.onTabSelected(MediaTab.FILES)
        advanceUntilIdle()

        // When
        viewModel.onFileClicked(viewModel.uiState.value.files.items.single().item)
        advanceUntilIdle()

        // Then
        verify(downloadAttachmentUseCase).invoke(DownloadAttachmentParams("doc"))
        verify(exportAttachmentUseCase, never()).invoke(any())
    }

    @Test
    fun `should offer no export in a whistle thread, for a file or a picture, whatever is asked`() = runTest {
        // Given
        conversation.value = conversation(type = ConversationType.WHISTLE)
        repository.items.value = listOf(media("photo"))
        repository.files.value = listOf(media("doc", AttachmentKind.FILE, "application/pdf"))
        val viewModel = viewModel()
        viewModel.onTabSelected(MediaTab.FILES)
        advanceUntilIdle()
        val photo = viewModel.uiState.value.media.items.single().item
        val doc = viewModel.uiState.value.files.items.single().item

        // When
        viewModel.onFileClicked(doc)
        viewModel.onAttachmentAction(doc, AttachmentAction.EXPORT)
        viewModel.onAttachmentAction(photo, AttachmentAction.EXPORT)
        advanceUntilIdle()

        // Then
        assertTrue(AttachmentAction.EXPORT !in doc.actions && AttachmentAction.EXPORT !in photo.actions)
        verify(exportAttachmentUseCase, never()).invoke(any())
        assertNull(viewModel.attachmentExport.state.value.menu)
    }

    @Test
    fun `should offer no export before the conversation is known`() = runTest {
        // Given
        conversation.value = null
        repository.files.value = listOf(media("doc", AttachmentKind.FILE, "application/pdf"))
        val viewModel = viewModel()
        viewModel.onTabSelected(MediaTab.FILES)
        advanceUntilIdle()

        // When / Then
        assertTrue(AttachmentAction.EXPORT !in viewModel.uiState.value.files.items.single().item.actions)
    }

    @Test
    fun `should leave when the conversation is deleted while the screen is open`() = runTest {
        // Given
        val viewModel = viewModel()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isGone)

        // When
        conversation.value = null
        advanceUntilIdle()

        // Then
        assertTrue(viewModel.uiState.value.isGone)
    }

    @Test
    fun `should not leave for a conversation it never found, and show empty tabs`() = runTest {
        // Given
        conversation.value = null
        val viewModel = viewModel()
        advanceUntilIdle()

        // When / Then
        assertFalse(viewModel.uiState.value.isGone)
        assertTrue(viewModel.uiState.value.media.items.isEmpty())
        assertFalse(viewModel.uiState.value.media.isLoading)
    }

    @Test
    fun `should read nothing without a conversation id`() = runTest {
        // Given
        val viewModel = viewModel(conversationId = "")
        advanceUntilIdle()

        // When
        viewModel.onTabSelected(MediaTab.LINKS)
        advanceUntilIdle()

        // Then
        assertTrue(repository.requests.isEmpty())
        assertFalse(viewModel.uiState.value.media.isLoading)
    }

    @Test
    fun `should go back through the navigation handler`() = runTest {
        // Given
        val viewModel = viewModel()

        // When
        viewModel.onBack()

        // Then
        verify(navigationHandler).navigateUp()
    }

    private fun media(
        id: String,
        kind: AttachmentKind = AttachmentKind.IMAGE,
        mediaType: String = if (kind == AttachmentKind.FILE) "application/pdf" else "image/jpeg",
        state: TransferState = TransferState.AVAILABLE,
        timestamp: Long = 1,
        expiresAt: Long? = null,
        name: String? = null,
        size: Long = 1_000,
        transferred: Long = 0,
        sender: String = PEER_DID,
    ) = ConversationMediaItem(
        attachment = Attachment(
            id = id,
            index = 0,
            kind = kind,
            mediaType = mediaType,
            sniffedType = null,
            filename = name,
            size = size,
            width = null,
            height = null,
            durationMs = null,
            transferState = state,
            transferredBytes = transferred,
            peerFetchState = null,
        ),
        messageId = "m-$id",
        senderId = sender,
        messageStatus = MessageStatus.DELIVERED,
        timestamp = timestamp,
        expiresAt = expiresAt,
    )

    private fun conversation(type: ConversationType = ConversationType.DIRECT) = Conversation(
        id = CONVERSATION,
        name = null,
        participants = listOf(
            Participant(OWN_DID, "Me", null, ParticipantRole.OWNER, 0L, isCurrentUser = true),
            Participant(PEER_DID, "Alice Johnson", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
        ),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = type,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )

    private data class Request(val kind: String, val conversationId: String, val limit: Int)

    /** The three lists, filtered by the clock and cut to the window as the database does, with every read noted. */
    private class FakeRepository : ConversationMediaRepository {
        val items = MutableStateFlow<List<ConversationMediaItem>>(emptyList())
        val files = MutableStateFlow<List<ConversationMediaItem>>(emptyList())
        val links = MutableStateFlow<List<LinkMessage>>(emptyList())
        val requests = mutableListOf<Request>()

        private fun <T> Flow<List<T>>.window(now: Long, limit: Int, expiresAt: (T) -> Long?): Flow<ConversationMediaPage<T>> = map { rows ->
            val listed = rows.filter { expiresAt(it).let { time -> time == null || time > now } }
            ConversationMediaPage(listed.take(limit), hasMore = listed.size > limit)
        }

        override fun observeMedia(conversationId: String, now: Long, limit: Int): Flow<ConversationMediaPage<ConversationMediaItem>> {
            requests += Request("media", conversationId, limit)
            return items.window(now, limit) { it.expiresAt }
        }

        override fun observeFiles(conversationId: String, now: Long, limit: Int): Flow<ConversationMediaPage<ConversationMediaItem>> {
            requests += Request("files", conversationId, limit)
            return files.window(now, limit) { it.expiresAt }
        }

        override fun observeLinkMessages(conversationId: String, now: Long, limit: Int): Flow<ConversationMediaPage<LinkMessage>> {
            requests += Request("links", conversationId, limit)
            return links.window(now, limit) { it.expiresAt }
        }
    }

    private companion object {
        const val CONVERSATION = "conversation-1"
        const val OWN_DID = "did:peer:2.Ez6LSpSelf"
        const val PEER_DID = "did:peer:2.Ez6LSpAlice"
        const val START = 1_700_000_000_000L
    }
}
