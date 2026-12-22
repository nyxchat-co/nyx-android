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
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageSearchResult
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
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The search of the Chats tab, through the real [ChatsViewModel]: each search keeps answering as the
 * query and the filter change, for the People, Messages and Groups filters alike.
 *
 * People answers with a stream that never ends (Room's live query over the conversations), so the
 * search of one query must hand over to the next instead of being waited for.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ChatsViewModelSearchTest {

    private val testDispatcher = StandardTestDispatcher()
    private val scheduler = testDispatcher.scheduler

    private val getUserProfileUseCase: GetUserProfileUseCase = mock()
    private val getConversationsUseCase: GetConversationsUseCase = mock()
    private val filterConversationsUseCase: FilterConversationsUseCase = mock()
    private val searchConversationsUseCase: SearchConversationsUseCase = mock()
    private val getRecentContactsUseCase: GetRecentContactsUseCase = mock()
    private val searchPeopleUseCase: SearchPeopleUseCase = mock()
    private val searchMessagesUseCase: SearchMessagesUseCase = mock()
    private val matchHiddenCodeUseCase: MatchHiddenCodeUseCase = mock()
    private val hiddenReveal = HiddenReveal()
    private val rig = SelectionTestRig(testDispatcher)
    private val getConversationForContactUseCase: GetConversationForContactUseCase = mock()
    private val getLeftGroupMemberNamesUseCase: GetLeftGroupMemberNamesUseCase = mock()
    private val getGroupsWeWereRemovedFromUseCase: GetGroupsWeWereRemovedFromUseCase = mock()
    private val openNoteToSelfUseCase: OpenNoteToSelfUseCase = mock()
    private val navigationHandler: NavigationHandler = mock()
    private val globalModalManager: GlobalModalManager = mock()

    private val alice = RecentContact(userId = "alice", displayName = "Alice Johnson", avatarUrl = null, lastContactedAt = 1L)
    private val bob = RecentContact(userId = "bob", displayName = "Bob Smith", avatarUrl = null, lastContactedAt = 2L)

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        kotlinx.coroutines.runBlocking {
            whenever(getUserProfileUseCase()).thenReturn(GetUserProfileUseCase.Result.Success(testUser("Me")))
            whenever(getConversationsUseCase()).thenReturn(flowOf(emptyList()))
            whenever(getRecentContactsUseCase()).thenReturn(flowOf(emptyList()))
            whenever(getLeftGroupMemberNamesUseCase()).thenReturn(flowOf(emptyMap()))
            whenever(getGroupsWeWereRemovedFromUseCase()).thenReturn(flowOf(emptySet()))
            whenever(searchPeopleUseCase(any())).thenReturn(flowOf(emptyList()))
            whenever(searchMessagesUseCase(any())).thenReturn(flowOf(emptyList()))
            whenever(matchHiddenCodeUseCase(any())).thenReturn(false)
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel() = ChatsViewModel(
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
        navigationHandler,
        NewConversationRoutes(navigationHandler, globalModalManager, openNoteToSelfUseCase, PaywallGate.Open),
        matchHiddenCodeUseCase,
        hiddenReveal,
        rig.factory,
        PlatformCapabilities,
    )

    /** Types [query] and lets the debounce and the search it starts run. */
    private fun ChatsViewModel.type(query: String) {
        onSearchQueryChanged(query)
        scheduler.advanceTimeBy(HOLD_MS + 1)
        scheduler.runCurrent()
    }

    private fun message(id: String, conversationId: String, type: ConversationType) = MessageSearchResult(
        messageId = id,
        conversationId = conversationId,
        conversationName = "Chat $conversationId",
        conversationAvatarUrl = null,
        conversationType = type,
        senderName = "Alice",
        senderId = "alice",
        messageContent = "hello $id",
        timestamp = 1L,
        isFromCurrentUser = false,
    )

    @Test
    fun `should show the people a second query finds, though the stream of the first never ends`() = runTest {
        // Given - Room's live queries: neither stream completes
        whenever(searchPeopleUseCase(SearchPeopleUseCase.Params("al"))).thenReturn(MutableStateFlow(listOf(alice)))
        whenever(searchPeopleUseCase(SearchPeopleUseCase.Params("bo"))).thenReturn(MutableStateFlow(listOf(bob)))
        val viewModel = viewModel()
        scheduler.runCurrent()
        viewModel.onSearchActivated()
        viewModel.type("al")
        assertEquals(listOf(alice), viewModel.uiState.value.searchResults)

        // When
        viewModel.type("bo")

        // Then
        assertEquals(listOf(bob), viewModel.uiState.value.searchResults)
    }

    @Test
    fun `should follow a person's stream while it keeps emitting, and the next query after it`() = runTest {
        // Given
        val aliceStream = MutableStateFlow(listOf(alice))
        whenever(searchPeopleUseCase(SearchPeopleUseCase.Params("al"))).thenReturn(aliceStream)
        whenever(searchPeopleUseCase(SearchPeopleUseCase.Params("bo"))).thenReturn(MutableStateFlow(listOf(bob)))
        val viewModel = viewModel()
        scheduler.runCurrent()
        viewModel.onSearchActivated()
        viewModel.type("al")

        // When - a new match lands in the first query's stream
        aliceStream.value = listOf(alice, bob)
        scheduler.runCurrent()

        // Then
        assertEquals(listOf(alice, bob), viewModel.uiState.value.searchResults)
    }

    @Test
    fun `should show the people of the filter's query again after the filter was left and picked once more`() = runTest {
        // Given - People searched, then the Messages filter picked
        whenever(searchPeopleUseCase(SearchPeopleUseCase.Params("al"))).thenReturn(MutableStateFlow(listOf(alice)))
        val viewModel = viewModel()
        scheduler.runCurrent()
        viewModel.onSearchActivated()
        viewModel.type("al")
        viewModel.onSearchFilterSelected(SearchFilter.MESSAGES)
        scheduler.runCurrent()
        assertTrue("people are not shown under Messages", viewModel.uiState.value.searchResults.isEmpty())

        // When
        viewModel.onSearchFilterSelected(SearchFilter.PEOPLE)
        scheduler.runCurrent()

        // Then
        assertEquals(listOf(alice), viewModel.uiState.value.searchResults)
    }

    @Test
    fun `should clear the results when search is closed, so the next search starts empty`() = runTest {
        // Given
        whenever(searchPeopleUseCase(SearchPeopleUseCase.Params("al"))).thenReturn(MutableStateFlow(listOf(alice)))
        val viewModel = viewModel()
        scheduler.runCurrent()
        viewModel.onSearchActivated()
        viewModel.type("al")
        assertEquals(listOf(alice), viewModel.uiState.value.searchResults)

        // When
        viewModel.onSearchDeactivated()
        scheduler.advanceTimeBy(HOLD_MS + 1)
        scheduler.runCurrent()
        viewModel.onSearchActivated()
        scheduler.runCurrent()

        // Then
        assertTrue(viewModel.uiState.value.searchResults.isEmpty())
    }

    @Test
    fun `should search direct chats' messages under Messages, and show a second query's results`() = runTest {
        // Given
        val first = message("m1", "c1", ConversationType.DIRECT)
        val second = message("m2", "c2", ConversationType.DIRECT)
        whenever(searchMessagesUseCase(SearchMessagesUseCase.Params("hel", ConversationType.DIRECT))).thenReturn(flowOf(listOf(first)))
        whenever(searchMessagesUseCase(SearchMessagesUseCase.Params("hell", ConversationType.DIRECT))).thenReturn(flowOf(listOf(second)))
        val viewModel = viewModel()
        scheduler.runCurrent()
        viewModel.onSearchActivated()
        viewModel.onSearchFilterSelected(SearchFilter.MESSAGES)
        viewModel.type("hel")
        assertEquals(listOf(first), viewModel.uiState.value.messageSearchResults)

        // When
        viewModel.type("hell")

        // Then
        assertEquals(listOf(second), viewModel.uiState.value.messageSearchResults)
        assertTrue(viewModel.uiState.value.shouldShowMessageSearchResults)
    }

    @Test
    fun `should search groups' messages under Groups, even when their stream never ends`() = runTest {
        // Given - the use case answers with a live stream
        val first = message("g1", "group1", ConversationType.GROUP)
        val second = message("g2", "group2", ConversationType.GROUP)
        whenever(searchMessagesUseCase(SearchMessagesUseCase.Params("te", ConversationType.GROUP))).thenReturn(MutableStateFlow(listOf(first)))
        whenever(searchMessagesUseCase(SearchMessagesUseCase.Params("tea", ConversationType.GROUP))).thenReturn(MutableStateFlow(listOf(second)))
        val viewModel = viewModel()
        scheduler.runCurrent()
        viewModel.onSearchActivated()
        viewModel.onSearchFilterSelected(SearchFilter.GROUPS)
        viewModel.type("te")
        assertEquals(listOf(first), viewModel.uiState.value.messageSearchResults)

        // When
        viewModel.type("tea")

        // Then
        assertEquals(listOf(second), viewModel.uiState.value.messageSearchResults)
    }

    @Test
    fun `should keep searching after one search failed`() = runTest {
        // Given - the first query's stream fails
        whenever(searchPeopleUseCase(SearchPeopleUseCase.Params("al"))).thenReturn(flow { throw IllegalStateException("closed") })
        whenever(searchPeopleUseCase(SearchPeopleUseCase.Params("bo"))).thenReturn(MutableStateFlow(listOf(bob)))
        val viewModel = viewModel()
        scheduler.runCurrent()
        viewModel.onSearchActivated()
        viewModel.type("al")
        assertTrue(viewModel.uiState.value.searchResults.isEmpty())

        // When
        viewModel.type("bo")

        // Then
        assertEquals(listOf(bob), viewModel.uiState.value.searchResults)
    }

    // The secret code

    @Test
    fun `the right code adds the Hidden chats row once the query settles, and no sooner`() = runTest {
        whenever(matchHiddenCodeUseCase("4821")).thenReturn(true)
        val viewModel = viewModel()
        scheduler.runCurrent()
        viewModel.onSearchActivated()

        viewModel.onSearchQueryChanged("4821")
        assertFalse("before the debounce there is no answer", viewModel.uiState.value.showHiddenChatsRow)
        scheduler.advanceTimeBy(HOLD_MS + 1)
        scheduler.runCurrent()

        assertTrue(viewModel.uiState.value.showHiddenChatsRow)
    }

    @Test
    fun `with every chat hidden the search still opens and the right code still shows the row`() = runTest {
        // Given no visible conversation at all, which is what a list with everything hidden streams
        whenever(matchHiddenCodeUseCase("4821")).thenReturn(true)
        val viewModel = viewModel()
        scheduler.runCurrent()
        assertTrue(viewModel.uiState.value.hasNoConversationsAtAll)

        // When the search is opened and the code typed
        viewModel.onSearchActivated()
        viewModel.type("4821")

        // Then it is active and the row is there
        assertTrue(viewModel.uiState.value.isSearchActive)
        assertTrue(viewModel.uiState.value.showHiddenChatsRow)
    }

    @Test
    fun `a wrong code behaves exactly like a search that matches nothing, a right one differs only by the row`() = runTest {
        // Given the same search twice, once with a matching code and once without
        whenever(matchHiddenCodeUseCase("4821")).thenReturn(true)
        val right = viewModel().also { scheduler.runCurrent() }
        right.onSearchActivated()
        right.type("4821")
        val rightState = right.uiState.value

        whenever(matchHiddenCodeUseCase("4821")).thenReturn(false)
        val wrong = viewModel().also { scheduler.runCurrent() }
        wrong.onSearchActivated()
        wrong.type("4821")
        val wrongState = wrong.uiState.value

        // Then only the row differs: the three searches ran and answered alike
        assertFalse(wrongState.showHiddenChatsRow)
        assertTrue(rightState.showHiddenChatsRow)
        assertEquals(wrongState, rightState.copy(showHiddenChatsRow = false))
        verify(searchPeopleUseCase, org.mockito.kotlin.times(2)).invoke(SearchPeopleUseCase.Params("4821"))
    }

    @Test
    fun `a wrong code is no signal, the ordinary results are the same whatever the match`() = runTest {
        whenever(searchPeopleUseCase(SearchPeopleUseCase.Params("1234"))).thenReturn(MutableStateFlow(listOf(alice)))
        val viewModel = viewModel()
        scheduler.runCurrent()
        viewModel.onSearchActivated()

        viewModel.type("1234")

        assertEquals(listOf(alice), viewModel.uiState.value.searchResults)
        assertFalse(viewModel.uiState.value.showHiddenChatsRow)
    }

    @Test
    fun `every non-blank query is checked, whatever its shape, and a blank one never`() = runTest {
        val viewModel = viewModel()
        scheduler.runCurrent()
        viewModel.onSearchActivated()

        viewModel.type("hello there")
        viewModel.type("4821")
        viewModel.type("   ")

        verify(matchHiddenCodeUseCase).invoke("hello there")
        verify(matchHiddenCodeUseCase).invoke("4821")
        verify(matchHiddenCodeUseCase, org.mockito.kotlin.never()).invoke("")
    }

    @Test
    fun `the prefixes of a number typed key by key are never asked, only the value that stays`() = runTest {
        val viewModel = viewModel()
        scheduler.runCurrent()
        viewModel.onSearchActivated()

        listOf("1", "12", "123", "1234", "12345", "123456").forEach {
            viewModel.onSearchQueryChanged(it)
            scheduler.advanceTimeBy(200)
            scheduler.runCurrent()
        }
        verify(matchHiddenCodeUseCase, org.mockito.kotlin.never()).invoke(any())

        scheduler.advanceTimeBy(HOLD_MS)
        scheduler.runCurrent()
        verify(matchHiddenCodeUseCase).invoke("123456")
        verify(matchHiddenCodeUseCase, org.mockito.kotlin.times(1)).invoke(any())
    }

    @Test
    fun `submitting the search asks a code-shaped query at once`() = runTest {
        whenever(matchHiddenCodeUseCase("4821")).thenReturn(true)
        val viewModel = viewModel()
        scheduler.runCurrent()
        viewModel.onSearchActivated()

        viewModel.onSearchQueryChanged("4821")
        viewModel.onSearchSubmitted()
        scheduler.runCurrent()

        assertTrue(viewModel.uiState.value.showHiddenChatsRow)
    }

    @Test
    fun `any edit drops the row at once, and closing the search drops it too`() = runTest {
        whenever(matchHiddenCodeUseCase("4821")).thenReturn(true)
        val viewModel = viewModel()
        scheduler.runCurrent()
        viewModel.onSearchActivated()
        viewModel.type("4821")
        assertTrue(viewModel.uiState.value.showHiddenChatsRow)

        viewModel.onSearchQueryChanged("48212")
        assertFalse("an edit drops the row before the debounce", viewModel.uiState.value.showHiddenChatsRow)
        scheduler.runCurrent()

        // The edit is undone before the debounce: the same query settles again and is answered again
        viewModel.onSearchQueryChanged("4821")
        scheduler.advanceTimeBy(HOLD_MS + 1)
        scheduler.runCurrent()
        assertTrue(viewModel.uiState.value.showHiddenChatsRow)

        viewModel.onSearchDeactivated()
        assertFalse(viewModel.uiState.value.showHiddenChatsRow)
    }

    @Test
    fun `an answer that arrives after the query was edited does not show the row`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        whenever(matchHiddenCodeUseCase("4821")).doSuspendableAnswer {
            gate.await()
            true
        }
        val viewModel = viewModel()
        scheduler.runCurrent()
        viewModel.onSearchActivated()
        viewModel.onSearchQueryChanged("4821")
        scheduler.advanceTimeBy(HOLD_MS + 1)

        // The user edits before the answer is used, and the answer then arrives
        viewModel.onSearchQueryChanged("4822")
        gate.complete(Unit)
        scheduler.runCurrent()

        assertFalse(viewModel.uiState.value.showHiddenChatsRow)
    }

    @Test
    fun `tapping the row reveals the hidden list, closes the search and opens the list once, single-top`() = runTest {
        whenever(matchHiddenCodeUseCase("4821")).thenReturn(true)
        val viewModel = viewModel()
        scheduler.runCurrent()
        viewModel.onSearchActivated()
        viewModel.type("4821")

        viewModel.onHiddenChatsRowClicked()
        viewModel.onHiddenChatsRowClicked()

        assertTrue(hiddenReveal.revealed.value)
        assertFalse(viewModel.uiState.value.isSearchActive)
        assertEquals("", viewModel.uiState.value.searchQuery)
        assertFalse(viewModel.uiState.value.showHiddenChatsRow)
        val options = argumentCaptor<NavOptionsBuilder.() -> Unit>()
        verify(navigationHandler, org.mockito.kotlin.times(2)).navigate(eq(Destinations.HIDDEN_CHATS), options.capture())
        options.allValues.forEach { assertTrue(navOptions(it).shouldLaunchSingleTop()) }
    }

    @Test
    fun `showing the chat list again conceals the hidden list`() = runTest {
        hiddenReveal.reveal()
        val viewModel = viewModel()
        scheduler.runCurrent()

        viewModel.onChatListShown()

        assertFalse(hiddenReveal.revealed.value)
    }

    private companion object {
        const val HOLD_MS = 800L
    }
}
