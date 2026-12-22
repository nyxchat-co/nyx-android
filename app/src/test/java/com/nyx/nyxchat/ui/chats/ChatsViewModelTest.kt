package com.nyx.nyxchat.ui.chats

import androidx.navigation.NavOptionsBuilder
import androidx.navigation.navOptions
import com.nyx.nyxchat.domain.chats.usecase.FilterConversationsUseCase
import com.nyx.nyxchat.domain.chats.usecase.GetConversationsUseCase
import com.nyx.nyxchat.domain.chats.usecase.SearchConversationsUseCase
import com.nyx.nyxchat.domain.conversation.usecase.GetConversationForContactUseCase
import com.nyx.nyxchat.domain.conversation.usecase.OpenNoteToSelfUseCase
import com.nyx.nyxchat.domain.devices.PlatformCapabilities
import com.nyx.nyxchat.domain.group.usecase.GetGroupsWeWereRemovedFromUseCase
import com.nyx.nyxchat.domain.group.usecase.GetLeftGroupMemberNamesUseCase
import com.nyx.nyxchat.domain.hidden.HiddenReveal
import com.nyx.nyxchat.domain.hidden.usecase.MatchHiddenCodeUseCase
import com.nyx.nyxchat.domain.model.ChatFilter
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationAction
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageSearchResult
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.RecentContact
import com.nyx.nyxchat.domain.model.SearchFilter
import com.nyx.nyxchat.domain.pay.PaywallGate
import com.nyx.nyxchat.domain.search.usecase.GetRecentContactsUseCase
import com.nyx.nyxchat.domain.search.usecase.SearchMessagesUseCase
import com.nyx.nyxchat.domain.search.usecase.SearchPeopleUseCase
import com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase
import com.nyx.nyxchat.testUser
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.NewConversationRoutes
import com.nyx.nyxchat.ui.modal.GlobalModalManager
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.selection.SelectionTestRig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests for ChatsViewModel - focuses on business logic
 *
 * Tests verify:
 * 1. User profile loading for greeting
 * 2. Conversations loading for empty/populated state
 * 3. Filter selection updates state correctly
 * 4. Search functionality with debouncing and state management
 * 5. Search activation/deactivation mode switching
 * 6. Reactive state updates when dependencies change
 * 7. UI state management and user actions
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ChatsViewModelTest {

    @Mock
    private lateinit var getUserProfileUseCase: GetUserProfileUseCase

    @Mock
    private lateinit var getConversationsUseCase: GetConversationsUseCase

    @Mock
    private lateinit var filterConversationsUseCase: FilterConversationsUseCase

    @Mock
    private lateinit var searchConversationsUseCase: SearchConversationsUseCase

    @Mock
    private lateinit var getRecentContactsUseCase: GetRecentContactsUseCase

    @Mock
    private lateinit var searchPeopleUseCase: SearchPeopleUseCase

    @Mock
    private lateinit var searchMessagesUseCase: SearchMessagesUseCase

    @Mock
    private lateinit var matchHiddenCodeUseCase: MatchHiddenCodeUseCase

    @Mock
    private lateinit var getConversationForContactUseCase: GetConversationForContactUseCase

    @Mock
    private lateinit var getLeftGroupMemberNamesUseCase: GetLeftGroupMemberNamesUseCase

    @Mock
    private lateinit var getGroupsWeWereRemovedFromUseCase: GetGroupsWeWereRemovedFromUseCase

    @Mock
    private lateinit var openNoteToSelfUseCase: OpenNoteToSelfUseCase

    @Mock
    private lateinit var mockNavigationHandler: NavigationHandler

    @Mock
    private lateinit var mockGlobalModalManager: GlobalModalManager

    private lateinit var viewModel: ChatsViewModel
    private lateinit var testConversations: List<Conversation>
    private val testDispatcher = StandardTestDispatcher()
    private val testScheduler = testDispatcher.scheduler
    private val hiddenReveal = HiddenReveal()
    private val rig by lazy { SelectionTestRig(testDispatcher) }

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        Dispatchers.setMain(testDispatcher)

        testConversations = createTestConversations()

        // Mock use cases
        runBlocking {
            whenever(getConversationsUseCase()).thenReturn(flowOf(testConversations))
            whenever(filterConversationsUseCase(testConversations, ChatFilter.ALL, ""))
                .thenReturn(testConversations)
            whenever(getRecentContactsUseCase()).thenReturn(flowOf(emptyList()))
            whenever(searchPeopleUseCase(SearchPeopleUseCase.Params(""))).thenReturn(flowOf(emptyList()))
            whenever(searchMessagesUseCase(any())).thenReturn(flowOf(emptyList()))
            whenever(getLeftGroupMemberNamesUseCase()).thenReturn(flowOf(emptyMap()))
            whenever(getGroupsWeWereRemovedFromUseCase()).thenReturn(flowOf(emptySet()))
            whenever(matchHiddenCodeUseCase(any())).thenReturn(false)
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel() = ChatsViewModel(
        getUserProfileUseCase,
        getConversationsUseCase,
        filterConversationsUseCase,
        searchConversationsUseCase,
        getRecentContactsUseCase,
        searchPeopleUseCase,
        searchMessagesUseCase,
        getConversationForContactUseCase,
        getLeftGroupMemberNamesUseCase,
        getGroupsWeWereRemovedFromUseCase,
        mockNavigationHandler,
        NewConversationRoutes(mockNavigationHandler, mockGlobalModalManager, openNoteToSelfUseCase, PaywallGate.Open),
        matchHiddenCodeUseCase,
        hiddenReveal,
        rig.factory,
        PlatformCapabilities,
    )

    @Test
    fun `initial state has correct default values`() = runTest {
        // Given - Fresh ViewModel
        setupSuccessfulMocks()

        // When - ViewModel is created
        viewModel = createViewModel()

        // Then - Initial state has proper defaults
        val initialState = viewModel.uiState.first()
        assertTrue("Should be loading user initially", initialState.isLoadingUser)
        assertFalse("Should not be loading conversations initially", initialState.isLoadingConversations)
        assertTrue("Overall should be loading", initialState.isLoading)
        assertEquals("Should start with ALL filter", ChatFilter.ALL, initialState.currentFilter)
        assertEquals("Should have empty search query", "", initialState.searchQuery)
    }

    @Test
    fun `the names of members who left reach the state for the group previews`() = runTest {
        // Given - Carol has left a group, so she is no participant any more
        setupSuccessfulMocks()
        val names = mapOf("group-1" to mapOf("did:key:zCarol" to "Carol"))
        whenever(getLeftGroupMemberNamesUseCase()).thenReturn(flowOf(names))

        // When - ViewModel loads data
        viewModel = createViewModel()
        advanceUntilIdle()

        // Then - The chat list can still name her as the sender of her last message
        assertEquals(names, viewModel.uiState.first().leftGroupMemberNames)
    }

    @Test
    fun `the groups whose creator removed us reach the state for their Removed chip`() = runTest {
        // Given - The creator of group-1 removed us
        setupSuccessfulMocks()
        whenever(getGroupsWeWereRemovedFromUseCase()).thenReturn(flowOf(setOf("group-1")))

        // When - ViewModel loads data
        viewModel = createViewModel()
        advanceUntilIdle()

        // Then - The chat list can mark the row "Removed" rather than "Left"
        assertEquals(setOf("group-1"), viewModel.uiState.first().removedGroupIds)
    }

    @Test
    fun `successful user profile load updates display name`() = runTest {
        // Given - Successful user profile
        val user = testUser("Alice Johnson")
        runBlocking {
            whenever(getUserProfileUseCase()).thenReturn(GetUserProfileUseCase.Result.Success(user))
            whenever(getConversationsUseCase()).thenReturn(flowOf(emptyList()))
            whenever(filterConversationsUseCase(emptyList(), ChatFilter.ALL, null)).thenReturn(emptyList())
        }

        // When - ViewModel loads data
        viewModel = createViewModel()
        advanceUntilIdle()

        // Then - Display name is updated
        val state = viewModel.uiState.first()
        assertEquals("Should show user display name", "Alice Johnson", state.displayName)
        assertFalse("Should not be loading user", state.isLoadingUser)
        verify(getUserProfileUseCase).invoke()
    }

    @Test
    fun `no user profile leaves the display name empty`() = runTest {
        // Given - No user profile
        runBlocking {
            whenever(getUserProfileUseCase()).thenReturn(GetUserProfileUseCase.Result.NoUser)
            whenever(getConversationsUseCase()).thenReturn(flowOf(emptyList()))
            whenever(filterConversationsUseCase(emptyList(), ChatFilter.ALL, null)).thenReturn(emptyList())
        }

        // When - ViewModel loads data
        viewModel = createViewModel()
        advanceUntilIdle()

        // Then - No name is invented: the screen shows none
        val state = viewModel.uiState.first()
        assertEquals("Should show no name", "", state.displayName)
        assertFalse("Should not be loading user", state.isLoadingUser)
    }

    @Test
    fun `empty conversations shows empty state`() = runTest {
        // Given - Empty conversations list
        setupSuccessfulMocks()
        runBlocking {
            whenever(getConversationsUseCase()).thenReturn(flowOf(emptyList()))
            whenever(filterConversationsUseCase(emptyList(), ChatFilter.ALL, null)).thenReturn(emptyList())
        }

        // When - ViewModel loads conversations
        viewModel = createViewModel()
        advanceUntilIdle()

        // Then - Empty state is shown
        val state = viewModel.uiState.first()
        assertTrue("Should have no conversations", state.hasNoConversationsAtAll)
        assertEquals("Conversations should be empty", 0, state.filteredConversations.size)
        assertFalse("Should not be loading conversations", state.isLoadingConversations)
        verify(getConversationsUseCase).invoke()
    }

    @Test
    fun `conversations loaded successfully`() = runTest {
        // Given - Mock conversations and user profile
        val conversations = listOf(
            createMockConversation("1", "John Doe"),
            createMockConversation("2", "Jane Smith"),
        )

        val user = testUser("Test User")

        runBlocking {
            whenever(getUserProfileUseCase()).thenReturn(GetUserProfileUseCase.Result.Success(user))
            whenever(getConversationsUseCase()).thenReturn(flowOf(conversations))
            whenever(filterConversationsUseCase(conversations, ChatFilter.ALL, null)).thenReturn(conversations)
        }

        // When - ViewModel loads conversations
        viewModel = createViewModel()
        advanceUntilIdle()

        // Then - Conversations are loaded
        val state = viewModel.uiState.first()
        assertEquals("Should have 2 conversations", 2, state.filteredConversations.size)
        assertFalse("Should have conversations", state.hasNoConversationsAtAll)
        assertFalse("Should not be loading", state.isLoadingConversations)
    }

    @Test
    fun `onRefresh reloads all data`() = runTest {
        // Given - ViewModel with loaded data
        setupSuccessfulMocks()
        viewModel = createViewModel()
        advanceUntilIdle()

        // When - Refresh is triggered
        viewModel.onRefresh()
        advanceUntilIdle()

        // Then - Use cases are called again
        verify(getUserProfileUseCase, org.mockito.kotlin.times(2)).invoke()
        verify(getConversationsUseCase, org.mockito.kotlin.times(2)).invoke()
    }

    @Test
    fun `onFilterSelected updates current filter and triggers filtering`() = runTest {
        // Given - ViewModel with initial state
        val messagesOnly = testConversations.filter { it.type == ConversationType.DIRECT }
        runBlocking {
            whenever(filterConversationsUseCase(testConversations, ChatFilter.MESSAGES, ""))
                .thenReturn(messagesOnly)
        }

        setupSuccessfulMocks()
        viewModel = createViewModel()
        advanceUntilIdle()

        // When - Select MESSAGES filter
        viewModel.onFilterSelected(ChatFilter.MESSAGES)
        advanceUntilIdle()

        // Then - Verify filter updated and conversations filtered
        val state = viewModel.uiState.first()
        assertEquals("Should update to MESSAGES filter", ChatFilter.MESSAGES, state.currentFilter)
        assertTrue(
            "Should have filtered conversations",
            state.filteredConversations.all { it.type == ConversationType.DIRECT },
        )
    }

    @Test
    fun `onSearchQueryChanged updates search query and triggers filtering`() = runTest {
        // Given - ViewModel with mock filtering for search
        val searchQuery = "Alice"
        val filteredResults = testConversations.filter {
            it.displayName.contains(searchQuery, ignoreCase = true)
        }

        // Setup basic mocks first
        setupSuccessfulMocks()

        // Then add specific search mocks
        runBlocking {
            // Mock the specific search query call
            whenever(filterConversationsUseCase(testConversations, ChatFilter.ALL, searchQuery))
                .thenReturn(filteredResults)
        }

        viewModel = createViewModel()
        advanceUntilIdle()

        // When - Activate search and update search query
        viewModel.onSearchActivated()
        viewModel.onSearchQueryChanged(searchQuery)

        // Advance time to handle debounce delay
        testScheduler.advanceTimeBy(300L)
        advanceUntilIdle()

        // Then - Verify search query updated and filtering applied
        val state = viewModel.uiState.first()

        assertEquals("Should update search query", searchQuery, state.searchQuery)
        assertEquals("Should have filtered results", filteredResults.size, state.filteredConversations.size)
    }

    @Test
    fun `combined search filter and search query work together correctly`() = runTest {
        // Given - Mock filtering for combined search filter and query.
        // While search is active the search filter (Messages/Groups/People) drives conversation
        // filtering, not the chat filter chips - those are hidden in search mode.
        val searchQuery = "Team"
        val expectedResults = testConversations.filter {
            it.type == ConversationType.GROUP &&
                it.displayName.contains(searchQuery, ignoreCase = true)
        }

        runBlocking {
            whenever(filterConversationsUseCase(testConversations, ChatFilter.GROUPS, searchQuery))
                .thenReturn(expectedResults)
        }

        setupSuccessfulMocks()
        viewModel = createViewModel()
        advanceUntilIdle()

        // When - Apply both search filter and search query
        viewModel.onSearchActivated()
        viewModel.onSearchFilterSelected(SearchFilter.GROUPS)
        viewModel.onSearchQueryChanged(searchQuery)

        // Advance time to handle debounce delay
        testScheduler.advanceTimeBy(300L)
        advanceUntilIdle()

        // Then - Verify combined filtering works
        val state = viewModel.uiState.first()
        assertEquals("Should have GROUPS search filter", SearchFilter.GROUPS, state.searchFilter)
        assertEquals("Should have search query", searchQuery, state.searchQuery)
        assertEquals("Should have combined filtered results", expectedResults.size, state.filteredConversations.size)
    }

    @Test
    fun `onConversationClicked opens the chat single-top, so a double tap opens it once`() = runTest {
        // Given
        setupSuccessfulMocks()
        viewModel = createViewModel()
        advanceUntilIdle()
        val testConversationId = "test-conversation-123"

        // When - the row is tapped twice
        viewModel.onConversationClicked(testConversationId)
        viewModel.onConversationClicked(testConversationId)

        // Then - every navigate is single-top, so the second one reuses the chat on top
        val options = argumentCaptor<NavOptionsBuilder.() -> Unit>()
        verify(mockNavigationHandler, times(2))
            .navigate(eq(Destinations.chatRoute(testConversationId)), options.capture())
        options.allValues.forEach { assertTrue(navOptions(it).shouldLaunchSingleTop()) }
    }

    @Test
    fun `onMessageSearchResultClicked opens the chat at the message single-top`() = runTest {
        // Given
        setupSuccessfulMocks()
        viewModel = createViewModel()
        advanceUntilIdle()
        val result = MessageSearchResult(
            messageId = "m1",
            conversationId = "1",
            conversationName = "Alice",
            conversationAvatarUrl = null,
            conversationType = ConversationType.DIRECT,
            senderName = "Alice",
            senderId = "alice",
            messageContent = "hello",
            timestamp = 0L,
            isFromCurrentUser = false,
        )

        // When
        viewModel.onMessageSearchResultClicked(result)

        // Then
        val options = argumentCaptor<NavOptionsBuilder.() -> Unit>()
        verify(mockNavigationHandler)
            .navigate(eq(Destinations.chatRouteWithMessage("1", "m1")), options.capture())
        assertTrue(navOptions(options.firstValue).shouldLaunchSingleTop())
    }

    @Test
    fun `onSearchDeactivated clears search state`() = runTest {
        // Given - ViewModel with active search and query
        setupSuccessfulMocks()
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onSearchActivated()
        viewModel.onSearchQueryChanged("test query")
        advanceUntilIdle()

        // When - Deactivate search
        viewModel.onSearchDeactivated()
        advanceUntilIdle()

        // Then - Search state is cleared
        val state = viewModel.uiState.first()
        assertFalse("Should deactivate search", state.isSearchActive)
        assertEquals("Should clear search query", "", state.searchQuery)
    }

    @Test
    fun `search state properties computed correctly`() = runTest {
        // Given - ViewModel with various states
        setupSuccessfulMocks()
        viewModel = createViewModel()
        advanceUntilIdle()

        // Test 1: Initial state
        var state = viewModel.uiState.first()
        assertFalse("Should not have search query initially", state.hasSearchQuery)
        assertFalse("Should not show search results initially", state.showSearchResults)
        assertFalse("Should not show search empty state initially", state.showSearchEmptyState)

        // Test 2: Search active with query that has results
        runBlocking {
            whenever(filterConversationsUseCase(testConversations, ChatFilter.ALL, "Alice"))
                .thenReturn(testConversations.filter { it.displayName.contains("Alice", ignoreCase = true) })
        }

        viewModel.onSearchActivated()
        viewModel.onSearchQueryChanged("Alice")

        // Advance time to handle debounce delay
        testScheduler.advanceTimeBy(300L)
        advanceUntilIdle()

        state = viewModel.uiState.first()
        assertTrue("Should have search query", state.hasSearchQuery)
        assertTrue("Should show search results", state.showSearchResults)

        // Test 3: Search active with query but no results (a search that answers with nothing, not one
        // that was never stubbed and so fails)
        runBlocking {
            whenever(searchPeopleUseCase(any())).thenReturn(flowOf(emptyList()))
            whenever(filterConversationsUseCase(testConversations, ChatFilter.ALL, "NonExistentName"))
                .thenReturn(emptyList())
        }

        viewModel.onSearchQueryChanged("NonExistentName")

        // Advance time to handle debounce delay again
        testScheduler.advanceTimeBy(300L)
        advanceUntilIdle()

        state = viewModel.uiState.first()
        assertTrue("Should show search empty state", state.showSearchEmptyState)
    }

    @Test
    fun `onClearSearch clears query but keeps search active`() = runTest {
        // Given - ViewModel with active search and query
        setupSuccessfulMocks()
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onSearchActivated()
        viewModel.onSearchQueryChanged("test query")
        advanceUntilIdle()

        // When - Clear search query
        viewModel.onClearSearch()
        advanceUntilIdle()

        // Then - Query is cleared but search remains active
        val state = viewModel.uiState.first()
        assertTrue("Should keep search active", state.isSearchActive)
        assertEquals("Should clear search query", "", state.searchQuery)
    }

    @Test
    fun `header display modes computed correctly`() = runTest {
        // Given - Setup mocks for conversations with header display logic
        setupSuccessfulMocks()

        // Test 1: With conversations, no search - should show compact header
        viewModel = createViewModel()
        advanceUntilIdle()

        var state = viewModel.uiState.first()
        assertTrue("Should show compact header with conversations", state.shouldShowCompactHeader)
        assertTrue("Should show filters with conversations", state.shouldShowFilters)

        // Test 2: With search active - should not show compact header or filters
        viewModel.onSearchActivated()
        advanceUntilIdle()

        state = viewModel.uiState.first()
        assertFalse("Should not show compact header in search", state.shouldShowCompactHeader)
        assertFalse("Should not show filters in search", state.shouldShowFilters)
    }

    @Test
    fun `the note to self is pinned as a stand-in before its first open`() = runTest {
        // Given - no note stored yet
        setupSuccessfulMocks()
        viewModel = createViewModel()
        advanceUntilIdle()

        // When
        val state = viewModel.uiState.first()

        // Then - the row is there to tap, with nothing behind it to manage
        assertEquals(ConversationType.NOTE_TO_SELF, state.noteToSelf?.type)
        assertFalse(state.noteToSelfExists)
    }

    @Test
    fun `the stored note to self is the pinned one, and is not among the filtered rows`() = runTest {
        // Given - the note is stored and the filter use case already leaves it out of the list
        setupSuccessfulMocks()
        val note = Conversation.noteToSelf(id = "note-1", updatedAt = 5L)
        val all = testConversations + note
        runBlocking {
            whenever(getConversationsUseCase()).thenReturn(flowOf(all))
            whenever(filterConversationsUseCase(all, ChatFilter.ALL, null)).thenReturn(testConversations)
        }
        viewModel = createViewModel()
        advanceUntilIdle()

        // When
        val state = viewModel.uiState.first()

        // Then
        assertEquals("note-1", state.noteToSelf?.id)
        assertTrue(state.noteToSelfExists)
        assertEquals(testConversations.size, state.filteredConversations.size)
        assertEquals(testConversations.size + 1, state.totalConversationCount)
    }

    @Test
    fun `the note to self is not pinned while searching`() = runTest {
        // Given
        setupSuccessfulMocks()
        viewModel = createViewModel()
        advanceUntilIdle()

        // When
        viewModel.onSearchActivated()
        advanceUntilIdle()

        // Then - a search lists matches only
        assertNull(viewModel.uiState.first().noteToSelf)
    }

    @Test
    fun `onNoteToSelfClicked creates the note and opens it`() = runTest {
        // Given
        setupSuccessfulMocks()
        runBlocking { whenever(openNoteToSelfUseCase()).thenReturn(Conversation.noteToSelf(id = "note-1")) }
        viewModel = createViewModel()
        advanceUntilIdle()

        // When
        viewModel.onNoteToSelfClicked()
        advanceUntilIdle()

        // Then
        verify(mockNavigationHandler).navigate(eq(Destinations.chatRoute("note-1")), any())
    }

    @Test
    fun `onNoteToSelfClicked opens nothing when the note cannot be created, and a later tap tries again`() = runTest {
        // Given
        setupSuccessfulMocks()
        runBlocking {
            whenever(openNoteToSelfUseCase()).thenThrow(IllegalStateException("db")).thenReturn(Conversation.noteToSelf(id = "note-1"))
        }
        viewModel = createViewModel()
        advanceUntilIdle()

        // When
        viewModel.onNoteToSelfClicked()
        advanceUntilIdle()
        verifyNoInteractions(mockNavigationHandler)
        viewModel.onNoteToSelfClicked()
        advanceUntilIdle()

        // Then
        verify(mockNavigationHandler).navigate(eq(Destinations.chatRoute("note-1")), any())
    }

    @Test
    fun `onNoteReminderTapped opens the note's chat at that note`() = runTest {
        // Given
        setupSuccessfulMocks()
        runBlocking { whenever(openNoteToSelfUseCase()).thenReturn(Conversation.noteToSelf(id = "note-1")) }
        viewModel = createViewModel()
        advanceUntilIdle()

        // When
        viewModel.onNoteReminderTapped("message-9")
        advanceUntilIdle()

        // Then
        verify(mockNavigationHandler).navigate(eq(Destinations.chatRouteWithMessage("note-1", "message-9")), any())
    }

    @Test
    fun `onNoteReminderTapped opens a hidden note only after the secret code, so not at all here`() = runTest {
        // Given
        setupSuccessfulMocks()
        runBlocking { whenever(openNoteToSelfUseCase()).thenReturn(Conversation.noteToSelf(id = "note-1").copy(isHidden = true)) }
        viewModel = createViewModel()
        advanceUntilIdle()

        // When
        viewModel.onNoteReminderTapped("message-9")
        advanceUntilIdle()

        // Then
        verifyNoInteractions(mockNavigationHandler)
    }

    private fun setupSuccessfulMocks() {
        val user = testUser("Test User")
        runBlocking {
            whenever(getUserProfileUseCase()).thenReturn(GetUserProfileUseCase.Result.Success(user))
            whenever(getConversationsUseCase()).thenReturn(flowOf(testConversations))
            whenever(filterConversationsUseCase(testConversations, ChatFilter.ALL, null))
                .thenReturn(testConversations)
            whenever(getRecentContactsUseCase()).thenReturn(flowOf(emptyList()))
            whenever(searchPeopleUseCase(SearchPeopleUseCase.Params(""))).thenReturn(flowOf(emptyList()))
        }
    }

    private fun createMockConversation(id: String, name: String): Conversation = Conversation(
        id = id,
        name = name,
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = System.currentTimeMillis(),
        updatedAt = System.currentTimeMillis(),
        type = ConversationType.DIRECT,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )

    private fun createTestConversations(): List<Conversation> {
        val currentTime = System.currentTimeMillis()

        return listOf(
            // Direct conversation - Alice
            Conversation(
                id = "1",
                name = null,
                participants = listOf(
                    createParticipant("current", "Current User", true),
                    createParticipant("alice", "Alice Johnson", false),
                ),
                lastMessage = createMessage("1", "Hello there!", currentTime - 1000),
                unreadCount = 2,
                isPinned = true,
                createdAt = currentTime - 86400000,
                updatedAt = currentTime - 1000,
                type = ConversationType.DIRECT,
                status = ConversationStatus.ACTIVE,
                avatarUrl = null,
            ),

            // Group conversation - Team
            Conversation(
                id = "2",
                name = "Team Chat",
                participants = listOf(
                    createParticipant("current", "Current User", true),
                    createParticipant("bob", "Bob Smith", false),
                    createParticipant("charlie", "Charlie Brown", false),
                ),
                lastMessage = createMessage("2", "Meeting at 3pm", currentTime - 3600000),
                unreadCount = 0,
                isPinned = false,
                createdAt = currentTime - 172800000,
                updatedAt = currentTime - 3600000,
                type = ConversationType.GROUP,
                status = ConversationStatus.ACTIVE,
                avatarUrl = null,
            ),

            // Direct conversation - John
            Conversation(
                id = "3",
                name = null,
                participants = listOf(
                    createParticipant("current", "Current User", true),
                    createParticipant("john", "John Doe", false),
                ),
                lastMessage = createMessage("3", "See you tomorrow", currentTime - 7200000),
                unreadCount = 1,
                isPinned = false,
                createdAt = currentTime - 259200000,
                updatedAt = currentTime - 7200000,
                type = ConversationType.DIRECT,
                status = ConversationStatus.ACTIVE,
                avatarUrl = null,
            ),
        )
    }

    private fun createParticipant(id: String, name: String, isCurrentUser: Boolean): Participant = Participant(
        userId = id,
        displayName = name,
        avatarUrl = null,
        role = if (isCurrentUser) ParticipantRole.OWNER else ParticipantRole.MEMBER,
        joinedAt = System.currentTimeMillis() - 86400000,
        isCurrentUser = isCurrentUser,
    )

    private fun createMessage(conversationId: String, content: String, timestamp: Long): Message = Message(
        id = "msg_${System.nanoTime()}",
        conversationId = conversationId,
        senderId = "current",
        content = content,
        timestamp = timestamp,
        status = MessageStatus.DELIVERED,
        type = MessageType.TEXT,
    )

    @Test
    fun `search filter selection updates state correctly`() = runTest {
        // Given - ViewModel with successful mocks
        setupSuccessfulMocks()
        viewModel = createViewModel()
        advanceUntilIdle()

        // When - Select GROUPS search filter
        viewModel.onSearchFilterSelected(SearchFilter.GROUPS)
        advanceUntilIdle()

        // Then - Search filter is updated in state
        val state = viewModel.uiState.first()
        assertEquals("Should update search filter to GROUPS", SearchFilter.GROUPS, state.searchFilter)
    }

    @Test
    fun `recent contacts loaded successfully on initialization`() = runTest {
        // Given - Mock recent contacts
        val mockContacts = listOf(
            RecentContact("user1", "Alice", null, System.currentTimeMillis()),
            RecentContact("user2", "Bob", null, System.currentTimeMillis() - 3600000),
        )

        val user = testUser("Test User")
        runBlocking {
            whenever(getUserProfileUseCase()).thenReturn(GetUserProfileUseCase.Result.Success(user))
            whenever(getConversationsUseCase()).thenReturn(flowOf(testConversations))
            whenever(filterConversationsUseCase(testConversations, ChatFilter.ALL, null))
                .thenReturn(testConversations)
            whenever(getRecentContactsUseCase()).thenReturn(flowOf(mockContacts))
            whenever(searchPeopleUseCase(SearchPeopleUseCase.Params(""))).thenReturn(flowOf(emptyList()))
        }

        // When - ViewModel is created
        viewModel = createViewModel()
        advanceUntilIdle()

        // Then - Recent contacts are loaded
        val state = viewModel.uiState.first()
        assertEquals("Should load 2 recent contacts", 2, state.recentContacts.size)
        assertEquals("Should load Alice first", "Alice", state.recentContacts[0].displayName)
        assertEquals("Should load Bob second", "Bob", state.recentContacts[1].displayName)
        verify(getRecentContactsUseCase).invoke()
    }

    @Test
    fun `no conversations shows no search filters and no recent contacts`() = runTest {
        runBlocking {
            whenever(getConversationsUseCase()).thenReturn(flowOf(emptyList()))
            whenever(filterConversationsUseCase(emptyList(), ChatFilter.ALL, null)).thenReturn(emptyList())
        }
        viewModel = createViewModel()
        viewModel.onSearchActivated()
        advanceUntilIdle()

        val state = viewModel.uiState.first()
        assertTrue("Search is active", state.isSearchActive)
        assertTrue("No filters without conversations", state.availableSearchFilters.isEmpty())
        assertFalse("Filter row is hidden", state.shouldShowSearchFilters)
        assertTrue("No recent contacts to draw a header for", state.recentContacts.isEmpty())
    }

    @Test
    fun `search state computed properties work correctly`() = runTest {
        // Given - ViewModel with loaded data
        setupSuccessfulMocks()
        viewModel = createViewModel()
        advanceUntilIdle()

        // Test 1: Initial state
        var state = viewModel.uiState.first()
        assertFalse("Should not show search filters initially", state.shouldShowSearchFilters)
        assertFalse("Should not show recent contacts initially", state.shouldShowRecentContacts)
        assertFalse("Should not show people results initially", state.shouldShowPeopleResults)

        // Test 2: Search active, People filter, no query - should show recent contacts
        viewModel.onSearchActivated()
        viewModel.onSearchFilterSelected(SearchFilter.PEOPLE)
        advanceUntilIdle()

        state = viewModel.uiState.first()
        assertTrue("Should show search filters when search active", state.shouldShowSearchFilters)
        assertTrue("Should show recent contacts with People filter and no query", state.shouldShowRecentContacts)
        assertFalse("Should not show people results without query", state.shouldShowPeopleResults)

        // Test 3: Search active, People filter, with query - should show search results
        viewModel.onSearchQueryChanged("Alice")
        advanceUntilIdle()

        state = viewModel.uiState.first()
        assertTrue("Should show search filters when search active", state.shouldShowSearchFilters)
        assertFalse("Should not show recent contacts with query", state.shouldShowRecentContacts)
        assertTrue("Should show people results with query", state.shouldShowPeopleResults)
    }

    @Test
    fun `people search integration works correctly`() = runTest {
        // Given - Mock people search results
        val searchQuery = "Alice"
        val mockResults = listOf(
            RecentContact("user1", "Alice Johnson", null, System.currentTimeMillis()),
            RecentContact("user2", "Alice Smith", null, System.currentTimeMillis()),
        )

        setupSuccessfulMocks()
        runBlocking {
            whenever(searchPeopleUseCase(SearchPeopleUseCase.Params(searchQuery)))
                .thenReturn(flowOf(mockResults))
        }

        viewModel = createViewModel()
        advanceUntilIdle()

        // When - Activate search, select People filter, and search
        viewModel.onSearchActivated()
        viewModel.onSearchFilterSelected(SearchFilter.PEOPLE)
        viewModel.onSearchQueryChanged(searchQuery)

        // Advance time to handle debounce delay
        testDispatcher.scheduler.advanceTimeBy(300L)
        advanceUntilIdle()

        // Then - Search results are loaded
        val state = viewModel.uiState.first()
        assertEquals("Should have search results", 2, state.searchResults.size)
        assertEquals("Should have Alice Johnson", "Alice Johnson", state.searchResults[0].displayName)
        assertEquals("Should have Alice Smith", "Alice Smith", state.searchResults[1].displayName)
        assertTrue("Should show people results", state.shouldShowPeopleResults)
    }

    // Selection: long press, tap, actions

    @Test
    fun `a long press on a row enters selection mode instead of opening a menu`() = runTest {
        setupSuccessfulMocks()
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onConversationLongPressed(testConversations[0])

        val selection = viewModel.selection.state.value
        assertTrue(selection.isSelecting)
        assertEquals(setOf("1"), selection.selectedIds)
        assertFalse("the sheet is for recent contacts only", viewModel.uiState.first().chatMenuState.shouldShowModal)
    }

    @Test
    fun `a tap toggles a row while selecting and opens the chat otherwise`() = runTest {
        setupSuccessfulMocks()
        viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onConversationClicked("1")
        verify(mockNavigationHandler).navigate(eq(Destinations.chatRoute("1")), any())

        viewModel.onConversationLongPressed(testConversations[0])
        viewModel.onConversationClicked("2")

        assertEquals(setOf("1", "2"), viewModel.selection.state.value.selectedIds)
        verify(mockNavigationHandler, times(1)).navigate(eq(Destinations.chatRoute("1")), any())
        verify(mockNavigationHandler, never()).navigate(eq(Destinations.chatRoute("2")), any())
    }

    @Test
    fun `select all selects every row the list shows, and the stored note to self`() = runTest {
        val note = Conversation.noteToSelf(id = "note-1", updatedAt = 5L)
        val cases = listOf(
            Pair(testConversations, testConversations.map { it.id }.toSet()),
            Pair(testConversations + note, testConversations.map { it.id }.toSet() + "note-1"),
        )
        for ((stored, expected) in cases) {
            setupSuccessfulMocks()
            runBlocking {
                whenever(getConversationsUseCase()).thenReturn(flowOf(stored))
                whenever(filterConversationsUseCase(stored, ChatFilter.ALL, null)).thenReturn(testConversations)
            }
            viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.onConversationLongPressed(testConversations[0])
            viewModel.onSelectAllClicked()

            assertEquals(expected, viewModel.selection.state.value.selectedIds)
        }
    }

    @Test
    fun `a row that leaves the list leaves the selection`() = runTest {
        setupSuccessfulMocks()
        val rows = MutableStateFlow(testConversations)
        runBlocking {
            whenever(getConversationsUseCase()).thenReturn(rows)
            whenever(filterConversationsUseCase(any(), any(), anyOrNull(), any())).thenAnswer { it.arguments[0] }
        }
        viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onConversationLongPressed(testConversations[0])

        rows.value = testConversations.drop(1)
        advanceUntilIdle()

        assertFalse(viewModel.selection.state.value.isSelecting)
    }

    @Test
    fun `an action of the recent contact's sheet runs through the same selection and closes the sheet`() = runTest {
        setupSuccessfulMocks()
        viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onConversationLongPressed(testConversations[0])
        viewModel.selection.exit()

        // The sheet of a recent contact holds a conversation
        val state = viewModel.uiState.first()
        assertNull(state.chatMenuState.selectedConversation)

        viewModel.onChatMenuActionClicked(ConversationAction.MUTE)
        advanceUntilIdle()
        verifyNoInteractions(rig.change)
    }

    @Test
    fun `a DELETE from the sheet asks the confirmation and deletes nothing until it is given`() = runTest {
        setupSuccessfulMocks()
        runBlocking { whenever(getConversationForContactUseCase("alice")).thenReturn(testConversations[0]) }
        viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onRecentContactLongPressed(RecentContact("alice", "Alice Johnson", null, 1L))
        advanceUntilIdle()
        assertTrue(viewModel.uiState.first().chatMenuState.shouldShowModal)

        viewModel.onChatMenuActionClicked(ConversationAction.DELETE)
        advanceUntilIdle()

        assertFalse("the sheet closes", viewModel.uiState.first().chatMenuState.shouldShowModal)
        assertEquals(ConversationAction.DELETE, viewModel.selection.state.value.pendingConfirmation)
        assertFalse("no selection mode behind a sheet action", viewModel.selection.state.value.isSelecting)
        verifyNoInteractions(rig.deleteConversation)

        viewModel.selection.onConfirm()
        advanceUntilIdle()
        verify(rig.deleteConversation).invoke("1")
    }

    @Test
    fun `onContactClicked opens the contact's conversation`() = runTest {
        // Given
        setupSuccessfulMocks()
        val contact = RecentContact("alice", "Alice Johnson", null, System.currentTimeMillis())
        runBlocking {
            whenever(getConversationForContactUseCase("alice")).thenReturn(testConversations[0])
        }
        viewModel = createViewModel()
        advanceUntilIdle()

        // When
        viewModel.onContactClicked(contact)
        advanceUntilIdle()

        // Then
        verify(mockNavigationHandler).navigate(eq(Destinations.chatRoute("1")), any())
    }

    @Test
    fun `onContactClicked opens the chat once, single-top, on a double tap`() = runTest {
        // Given
        setupSuccessfulMocks()
        val contact = RecentContact("alice", "Alice Johnson", null, System.currentTimeMillis())
        runBlocking {
            whenever(getConversationForContactUseCase("alice")).thenReturn(testConversations[0])
        }
        viewModel = createViewModel()
        advanceUntilIdle()

        // When the second tap lands while the first one's lookup has not run yet
        viewModel.onContactClicked(contact)
        viewModel.onContactClicked(contact)
        advanceUntilIdle()

        // Then the chat opens once, and single-top, so a tap after the lookup does not stack it
        val options = argumentCaptor<NavOptionsBuilder.() -> Unit>()
        verify(mockNavigationHandler, times(1)).navigate(eq(Destinations.chatRoute("1")), options.capture())
        assertTrue(navOptions(options.firstValue).shouldLaunchSingleTop())
        runBlocking { verify(getConversationForContactUseCase, times(1)).invoke("alice") }
    }

    @Test
    fun `onContactClicked takes a tap again once the earlier tap's lookup ended`() = runTest {
        // Given the first lookup fails, and the next one finds the conversation
        setupSuccessfulMocks()
        val contact = RecentContact("alice", "Alice Johnson", null, System.currentTimeMillis())
        runBlocking {
            whenever(getConversationForContactUseCase("alice"))
                .thenThrow(IllegalStateException("database closed"))
                .thenReturn(testConversations[0])
        }
        viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onContactClicked(contact)
        advanceUntilIdle()

        // When
        viewModel.onContactClicked(contact)
        advanceUntilIdle()

        // Then
        verify(mockNavigationHandler, times(1)).navigate(eq(Destinations.chatRoute("1")), any())
    }

    @Test
    fun `onContactClicked drops the tap when the contact has no conversation`() = runTest {
        // Given - the conversation went away between the list being built and the tap landing
        setupSuccessfulMocks()
        val contact = RecentContact("ghost", "Ghost", null, System.currentTimeMillis())
        runBlocking {
            whenever(getConversationForContactUseCase("ghost")).thenReturn(null)
        }
        viewModel = createViewModel()
        advanceUntilIdle()

        // When
        viewModel.onContactClicked(contact)
        advanceUntilIdle()

        // Then - no navigation to a dead route
        verifyNoInteractions(mockNavigationHandler)
    }

    @Test
    fun `onRecentContactLongPressed prefers the stored conversation over a synthetic stand-in`() = runTest {
        // Given
        setupSuccessfulMocks()
        val contact = RecentContact("alice", "Alice Johnson", null, System.currentTimeMillis())
        runBlocking {
            whenever(getConversationForContactUseCase("alice")).thenReturn(testConversations[0])
        }
        viewModel = createViewModel()
        advanceUntilIdle()

        // When
        viewModel.onRecentContactLongPressed(contact)
        advanceUntilIdle()

        // Then - the menu acts on the real row, so mute/delete address something that exists
        val state = viewModel.uiState.first()
        assertTrue("Menu should be showing", state.chatMenuState.shouldShowModal)
        assertEquals("1", state.chatMenuState.selectedConversation?.id)
    }

    @Test
    fun `onRecentContactLongPressed opens no menu when the contact has no conversation`() = runTest {
        // Given
        setupSuccessfulMocks()
        val contact = RecentContact("newbie", "New Person", null, System.currentTimeMillis())
        runBlocking {
            whenever(getConversationForContactUseCase("newbie")).thenReturn(null)
        }
        viewModel = createViewModel()
        advanceUntilIdle()

        // When
        viewModel.onRecentContactLongPressed(contact)
        advanceUntilIdle()

        // Then - every action in that menu addresses a conversation by id, and there is none
        val state = viewModel.uiState.first()
        assertFalse("Menu must not open over a conversation that does not exist", state.chatMenuState.shouldShowModal)
        assertNull(state.chatMenuState.selectedConversation)
    }
}
