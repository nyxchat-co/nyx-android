package com.nyx.nyxchat.ui.chats

import com.nyx.nyxchat.domain.chats.usecase.FilterConversationsUseCase
import com.nyx.nyxchat.domain.chats.usecase.GetConversationsUseCase
import com.nyx.nyxchat.domain.chats.usecase.SearchConversationsUseCase
import com.nyx.nyxchat.domain.conversation.usecase.GetConversationForContactUseCase
import com.nyx.nyxchat.domain.devices.PlatformCapabilities
import com.nyx.nyxchat.domain.group.usecase.GetGroupsWeWereRemovedFromUseCase
import com.nyx.nyxchat.domain.group.usecase.GetLeftGroupMemberNamesUseCase
import com.nyx.nyxchat.domain.hidden.HiddenReveal
import com.nyx.nyxchat.domain.hidden.usecase.MatchHiddenCodeUseCase
import com.nyx.nyxchat.domain.model.ChatFilter
import com.nyx.nyxchat.domain.pay.PaywallGate
import com.nyx.nyxchat.domain.search.usecase.GetRecentContactsUseCase
import com.nyx.nyxchat.domain.search.usecase.SearchMessagesUseCase
import com.nyx.nyxchat.domain.search.usecase.SearchPeopleUseCase
import com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase
import com.nyx.nyxchat.testUser
import com.nyx.nyxchat.ui.NewConversationRoutes
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.selection.SelectionTestRig
import com.nyx.nyxchat.ui.selection.selectionConversation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The unread chip of the Chats tab, with the real filter: a row read while it is on stays until the filter changes. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ChatsViewModelUnreadFilterTest {

    private val testDispatcher = StandardTestDispatcher()
    private val scheduler = testDispatcher.scheduler
    private val getConversationsUseCase: GetConversationsUseCase = mock()
    private val unread = selectionConversation("unread").copy(unreadCount = 3)
    private val read = selectionConversation("read")
    private val rows = MutableStateFlow(listOf(unread, read))

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        runBlocking { whenever(getConversationsUseCase()).thenReturn(rows) }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(): ChatsViewModel {
        val getUserProfile: GetUserProfileUseCase = mock()
        val getRecentContacts: GetRecentContactsUseCase = mock()
        val searchPeople: SearchPeopleUseCase = mock()
        val searchMessages: SearchMessagesUseCase = mock()
        val matchHiddenCode: MatchHiddenCodeUseCase = mock()
        runBlocking {
            whenever(getUserProfile()).thenReturn(GetUserProfileUseCase.Result.Success(testUser("Me")))
            whenever(getRecentContacts()).thenReturn(flowOf(emptyList()))
            whenever(searchPeople(any())).thenReturn(flowOf(emptyList()))
            whenever(searchMessages(any())).thenReturn(flowOf(emptyList()))
            whenever(matchHiddenCode(any())).thenReturn(false)
        }
        return ChatsViewModel(
            getUserProfile,
            getConversationsUseCase,
            FilterConversationsUseCase(),
            mock<SearchConversationsUseCase>(),
            getRecentContacts,
            searchPeople,
            searchMessages,
            mock<GetConversationForContactUseCase>(),
            mock<GetLeftGroupMemberNamesUseCase>().also { runBlocking { whenever(it()).thenReturn(flowOf(emptyMap())) } },
            mock<GetGroupsWeWereRemovedFromUseCase>().also { runBlocking { whenever(it()).thenReturn(flowOf(emptySet())) } },
            mock<NavigationHandler>(),
            NewConversationRoutes(mock(), mock(), mock(), PaywallGate.Open),
            matchHiddenCode,
            HiddenReveal(),
            SelectionTestRig(testDispatcher).factory,
            PlatformCapabilities,
        )
    }

    private fun ChatsViewModel.listed() = uiState.value.filteredConversations.map { it.id }

    @Test
    fun `a chat read while the unread filter is on stays until the filter is left`() = runTest {
        val viewModel = viewModel()
        scheduler.advanceUntilIdle()
        viewModel.onFilterSelected(ChatFilter.UNREAD)
        scheduler.advanceUntilIdle()
        assertEquals(listOf("unread"), viewModel.listed())

        rows.value = listOf(unread.copy(unreadCount = 0), read)
        scheduler.advanceUntilIdle()
        assertEquals(listOf("unread"), viewModel.listed())

        viewModel.onFilterSelected(ChatFilter.ALL)
        scheduler.advanceUntilIdle()
        viewModel.onFilterSelected(ChatFilter.UNREAD)
        scheduler.advanceUntilIdle()
        assertEquals(emptyList<String>(), viewModel.listed())
    }
}
