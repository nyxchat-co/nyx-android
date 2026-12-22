package com.nyx.nyxchat.ui.chats

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.chats.usecase.FilterConversationsUseCase
import com.nyx.nyxchat.domain.chats.usecase.GetConversationsUseCase
import com.nyx.nyxchat.domain.chats.usecase.SearchConversationsUseCase
import com.nyx.nyxchat.domain.conversation.usecase.GetConversationForContactUseCase
import com.nyx.nyxchat.domain.devices.PlatformCapabilities
import com.nyx.nyxchat.domain.group.usecase.GetGroupsWeWereRemovedFromUseCase
import com.nyx.nyxchat.domain.group.usecase.GetLeftGroupMemberNamesUseCase
import com.nyx.nyxchat.domain.hidden.HiddenReveal
import com.nyx.nyxchat.domain.hidden.usecase.MatchHiddenCodeUseCase
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.SearchFilter
import com.nyx.nyxchat.domain.pay.PaywallGate
import com.nyx.nyxchat.domain.search.usecase.GetRecentContactsUseCase
import com.nyx.nyxchat.domain.search.usecase.SearchMessagesUseCase
import com.nyx.nyxchat.domain.search.usecase.SearchPeopleUseCase
import com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase
import com.nyx.nyxchat.testUser
import com.nyx.nyxchat.ui.NewConversationRoutes
import com.nyx.nyxchat.ui.error.ErrorHandler
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.selection.SelectionTestRig
import com.nyx.nyxchat.ui.selection.selectionConversation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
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
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the Chats tab does when a read fails: the list it already shows stays, an empty list says
 * the load failed instead of "no chats", the banner offers a retry that collects the stream again,
 * and a search that fails says so instead of showing "no results".
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ChatsViewModelErrorTest {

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
    private val rig = SelectionTestRig(testDispatcher)
    private val errorHandler: ErrorHandler = mock()

    private val rows = listOf(selectionConversation("a"), selectionConversation("b"))

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        kotlinx.coroutines.runBlocking {
            whenever(getUserProfileUseCase()).thenReturn(GetUserProfileUseCase.Result.Success(testUser("Me")))
            whenever(getRecentContactsUseCase()).thenReturn(flowOf(emptyList()))
            whenever(searchPeopleUseCase(any())).thenReturn(flowOf(emptyList()))
            whenever(searchMessagesUseCase(any())).thenReturn(flowOf(emptyList()))
            whenever(matchHiddenCodeUseCase(any())).thenReturn(false)
            whenever(filterConversationsUseCase(any(), any(), anyOrNull(), any())).thenAnswer { it.arguments[0] as List<Conversation> }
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
        mock<GetConversationForContactUseCase>(),
        mock<GetLeftGroupMemberNamesUseCase>().also { kotlinx.coroutines.runBlocking { whenever(it()).thenReturn(flowOf(emptyMap())) } },
        mock<GetGroupsWeWereRemovedFromUseCase>().also { kotlinx.coroutines.runBlocking { whenever(it()).thenReturn(flowOf(emptySet())) } },
        mock<NavigationHandler>(),
        NewConversationRoutes(mock(), mock(), mock(), PaywallGate.Open),
        matchHiddenCodeUseCase,
        HiddenReveal(),
        rig.factory,
        PlatformCapabilities,
    ).also { it.globalErrorHandler = errorHandler }

    /** A stream that delivers [first] and then fails. */
    private fun failingAfter(first: List<Conversation>?): Flow<List<Conversation>> = flow {
        first?.let { emit(it) }
        throw IllegalStateException("database is closed")
    }

    @Test
    fun `a stream that fails before any list leaves the load-failed state, not the empty one`() = runTest {
        whenever(getConversationsUseCase()).thenReturn(failingAfter(null))

        val viewModel = viewModel()
        scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.conversationsLoadFailed)
        assertTrue(state.showLoadFailedState)
        assertFalse("A failed read claimed there are no chats", state.hasNoConversationsAtAll)
        assertFalse(state.shouldShowFullEmptyState)
        assertFalse(state.isLoadingConversations)
    }

    @Test
    fun `a stream that fails after a list keeps that list`() = runTest {
        whenever(getConversationsUseCase()).thenReturn(failingAfter(rows))

        val viewModel = viewModel()
        scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(rows, state.filteredConversations)
        assertTrue(state.conversationsLoadFailed)
        assertFalse("The list is held, so the page does not give way to the error state", state.showLoadFailedState)
    }

    @Test
    fun `the failure is told in a banner whose retry collects the stream again`() = runTest {
        whenever(getConversationsUseCase()).thenReturn(failingAfter(null))
        val viewModel = viewModel()
        scheduler.advanceUntilIdle()

        val error = argumentCaptor<AppError>()
        val action = argumentCaptor<() -> Unit>()
        verify(errorHandler).handleError(error.capture(), anyOrNull(), action.capture())
        assertEquals(R.string.error_chats_load_failed, (error.firstValue as AppError.ActionFailed).messageResId)

        // When the person taps the retry and the stream works this time
        whenever(getConversationsUseCase()).thenReturn(flowOf(rows))
        action.firstValue()
        scheduler.advanceUntilIdle()

        // Then the list is there and the failure is gone
        val state = viewModel.uiState.value
        assertEquals(rows, state.filteredConversations)
        assertFalse(state.conversationsLoadFailed)
    }

    @Test
    fun `the retry of the load-failed state collects the stream again`() = runTest {
        whenever(getConversationsUseCase()).thenReturn(failingAfter(null))
        val viewModel = viewModel()
        scheduler.advanceUntilIdle()
        whenever(getConversationsUseCase()).thenReturn(flowOf(rows))

        viewModel.onRetryLoadConversations()
        scheduler.advanceUntilIdle()

        assertFalse(viewModel.uiState.value.conversationsLoadFailed)
        assertEquals(rows, viewModel.uiState.value.filteredConversations)
    }

    @Test
    fun `a refresh does not leave two collectors of the list running`() = runTest {
        val live = MutableSharedFlow<List<Conversation>>(replay = 1)
        live.tryEmit(rows)
        whenever(getConversationsUseCase()).thenReturn(live)
        val viewModel = viewModel()
        scheduler.advanceUntilIdle()

        viewModel.onRefresh()
        scheduler.advanceUntilIdle()

        // One stream collector is left: the first one was replaced
        assertEquals(1, live.subscriptionCount.value)
    }

    @Test
    fun `a people search that fails is no search with no results, and a retry asks again`() = runTest {
        whenever(getConversationsUseCase()).thenReturn(flowOf(rows))
        whenever(searchPeopleUseCase(any())).thenReturn(flow { throw IllegalStateException("db") })
        val viewModel = viewModel()
        scheduler.advanceUntilIdle()
        viewModel.onSearchActivated()

        viewModel.onSearchQueryChanged("ali")
        scheduler.advanceTimeBy(DEBOUNCE_MS + 1)
        scheduler.runCurrent()

        val failed = viewModel.uiState.value
        assertTrue(failed.searchFailed)
        assertTrue(failed.showSearchFailedState)
        assertFalse("A failed search showed as no results", failed.showSearchEmptyState)

        // When the retry finds the search working
        whenever(searchPeopleUseCase(any())).thenReturn(flowOf(emptyList()))
        viewModel.onRetrySearch()
        scheduler.runCurrent()

        // Then the failure is gone and "no results" is the honest answer
        val after = viewModel.uiState.value
        assertFalse(after.searchFailed)
        assertTrue(after.showSearchEmptyState)
    }

    @Test
    fun `a message search that fails says so, and a new query clears it`() = runTest {
        whenever(getConversationsUseCase()).thenReturn(flowOf(rows))
        whenever(searchMessagesUseCase(any())).thenReturn(flow { throw IllegalStateException("db") })
        val viewModel = viewModel()
        scheduler.advanceUntilIdle()
        viewModel.onSearchActivated()
        viewModel.onSearchFilterSelected(SearchFilter.MESSAGES)

        viewModel.onSearchQueryChanged("hello")
        scheduler.advanceTimeBy(DEBOUNCE_MS + 1)
        scheduler.runCurrent()
        assertTrue(viewModel.uiState.value.showSearchFailedState)

        whenever(searchMessagesUseCase(any())).thenReturn(flowOf(emptyList()))
        viewModel.onSearchQueryChanged("hello again")
        scheduler.advanceTimeBy(DEBOUNCE_MS + 1)
        scheduler.runCurrent()

        assertFalse(viewModel.uiState.value.searchFailed)
    }

    @Test
    fun `a successful reload clears the load-failed state`() = runTest {
        whenever(getConversationsUseCase()).thenReturn(failingAfter(rows))
        val viewModel = viewModel()
        scheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.conversationsLoadFailed)

        whenever(getConversationsUseCase()).thenReturn(flowOf(rows))
        viewModel.onRefresh()
        scheduler.advanceUntilIdle()

        assertFalse(viewModel.uiState.value.conversationsLoadFailed)
        verify(getConversationsUseCase, times(2)).invoke()
    }

    private companion object {
        const val DEBOUNCE_MS = 300L
    }
}
