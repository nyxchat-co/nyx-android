package com.nyx.nyxchat.desktop

import com.nyx.nyxchat.domain.devices.ObserveChatSetupUseCase
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.runComposeUiTest
import com.nyx.nyxchat.desktop.shell.TwoPaneShell
import com.nyx.nyxchat.desktop.shell.onEscape
import com.nyx.nyxchat.domain.chats.usecase.FilterConversationsUseCase
import com.nyx.nyxchat.domain.chats.usecase.GetConversationsUseCase
import com.nyx.nyxchat.domain.chats.usecase.SearchConversationsUseCase
import com.nyx.nyxchat.domain.conversation.usecase.ChangeConversationsUseCase
import com.nyx.nyxchat.domain.conversation.usecase.GetConversationForContactUseCase
import com.nyx.nyxchat.domain.devices.PlatformCapabilities
import com.nyx.nyxchat.domain.group.usecase.GetGroupsWeWereRemovedFromUseCase
import com.nyx.nyxchat.domain.group.usecase.GetLeftGroupMemberNamesUseCase
import com.nyx.nyxchat.domain.hidden.HiddenReveal
import com.nyx.nyxchat.domain.hidden.usecase.MatchHiddenCodeUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageSearchResult
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.pay.PaywallGate
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.search.usecase.GetRecentContactsUseCase
import com.nyx.nyxchat.domain.search.usecase.SearchMessagesUseCase
import com.nyx.nyxchat.domain.search.usecase.SearchPeopleUseCase
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.tor.usecase.GetRebindProgressUseCase
import com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase
import com.nyx.nyxchat.ui.NewConversationRoutes
import com.nyx.nyxchat.ui.chats.ChatMoveBannerViewModel
import com.nyx.nyxchat.ui.chats.ChatsViewModel
import com.nyx.nyxchat.ui.chats.HistoryBannerViewModel
import com.nyx.nyxchat.domain.devices.HistoryState
import com.nyx.nyxchat.ui.components.GlassScene
import com.nyx.nyxchat.ui.modal.GlobalModalManager
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.platform.BackHandlers
import com.nyx.nyxchat.ui.security.PinStepUp
import com.nyx.nyxchat.ui.selection.ConversationSelectionFactory
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.window.ChatListPane
import com.nyx.nyxchat.ui.window.WindowMenuHost
import com.nyx.nyxchat.ui.window.WindowMenuState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyBlocking
import org.mockito.kotlin.whenever

@OptIn(ExperimentalTestApi::class)
class ChatsScreenRenderTest {
    @Test
    fun `the chat list shows the conversations of the repository in the left pane`() = runComposeUiTest {
        val viewModel = viewModelOver(listOf(group("1", "Team Chat", "Hello there!"), group("2", "Reading Club", "See you at six")))

        setContent {
            MyApplicationTheme {
                GlassScene {
                    TwoPaneShell(list = { ChatListPane(null, viewModel, moveBanner(), historyBanner(), onArchive = {}) }, pane = {}, showList = flowOf())
                }
            }
        }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Team Chat").fetchSemanticsNodes().isNotEmpty() }

        onNodeWithText("Team Chat").assertExists()
        onNodeWithText("Reading Club").assertExists()
    }

    @Test
    fun `the menu of a chat pins that chat and closes`() = runComposeUiTest {
        val viewModel = viewModelOver(listOf(group("1", "Team Chat", "Hello there!"), group("2", "Reading Club", "See you at six")))
        show(viewModel)

        onNodeWithText("Reading Club").performMouseInput { rightClick() }
        waitForIdle()
        onNodeWithText("Mute").assertIsDisplayed()
        onNodeWithText("Pin").performClick()
        waitForIdle()

        onNodeWithText("Mute").assertDoesNotExist()
        verifyBlocking(change) { pin(listOf("2"), true) }
    }

    @Test
    fun `Escape closes the menu, then the search, before what is open behind them`() = runComposeUiTest {
        show(viewModelOver(listOf(group("1", "Team Chat", "Hello there!"))))
        onNodeWithContentDescription("Search").performTextInput("team")
        onNode(isFocused()).performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        onNodeWithContentDescription("Clear search").assertDoesNotExist()
        assertEquals(0, escapesLeft)

        onNodeWithText("Team Chat").performMouseInput { rightClick() }
        waitForIdle()
        onNode(isFocused()).performKeyInput { pressKey(Key.Escape) }
        waitForIdle()

        onNodeWithText("Pin").assertDoesNotExist()
        onNodeWithText("Team Chat").assertIsDisplayed()
        assertEquals(0, escapesLeft)
    }

    @Test
    fun `the arrows stay in the menu and the search has the focus again after it`() = runComposeUiTest {
        show(viewModelOver(listOf(group("1", "Team Chat", "Hello there!"))))
        onNodeWithContentDescription("Search").performClick()

        onNodeWithText("Team Chat").performMouseInput { rightClick() }
        waitForIdle()
        repeat(12) { onNode(isFocused()).performKeyInput { pressKey(Key.DirectionDown) } }
        onNode(isFocused()).assertExists()
        onNode(isFocused()).performKeyInput { pressKey(Key.Escape) }
        waitForIdle()

        onNodeWithText("Pin").assertDoesNotExist()
        onNodeWithContentDescription("Search").assertIsFocused()
    }

    @Test
    fun `the search is there with no chat in sight, as the secret code is typed in it`() = runComposeUiTest {
        show(viewModelOver(emptyList()), until = "No chats yet")

        onNodeWithContentDescription("Search").assertIsDisplayed()
    }

    @Test
    fun `one search finds chats by name and messages of every kind`() = runComposeUiTest {
        val found = MessageSearchResult("m9", "2", "Reading Club", null, null, ConversationType.GROUP, "Friend", "friend", "Bring the team list", 0L, false)
        show(viewModelOver(listOf(group("1", "Team Chat", "Hello there!"), group("2", "Reading Club", "See you at six")), listOf(found)))

        onNodeWithContentDescription("Search").performTextInput("team")
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Bring the team list", substring = true).fetchSemanticsNodes().isNotEmpty() }

        onNodeWithText("Team Chat").assertIsDisplayed()
        verify(searchMessages).invoke(SearchMessagesUseCase.Params("team", null))
        onNodeWithContentDescription("Clear search").performClick()
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("See you at six", substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    private val change = mock<ChangeConversationsUseCase>()
    private val searchMessages = mock<SearchMessagesUseCase>()

    /** How often Escape went past the list to what is open beside it. */
    private var escapesLeft = 0

    private fun ComposeUiTest.show(viewModel: ChatsViewModel, until: String = "Team Chat") {
        setContent {
            MyApplicationTheme {
                GlassScene {
                    Box(Modifier.onEscape { BackHandlers.dispatch() || true.also { escapesLeft++ } }) {
                        WindowMenuHost(remember { WindowMenuState() }) { ChatListPane(null, viewModel, moveBanner(), historyBanner(), onArchive = {}) }
                    }
                }
            }
        }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(until).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun historyBanner() = HistoryBannerViewModel(mock { on { state } doReturn MutableStateFlow<HistoryState?>(null) })

    private fun moveBanner() = ChatMoveBannerViewModel(mock<GetRebindProgressUseCase>(), mock<MaxAnonymityMode>())

    private fun viewModelOver(conversations: List<Conversation>, found: List<MessageSearchResult> = emptyList()): ChatsViewModel {
        val repository = mock<MessageRepository>()
        whenever(repository.getConversations()).thenReturn(flowOf(conversations))
        val navigation = mock<NavigationHandler>()
        val recentContacts = mock<GetRecentContactsUseCase>()
        val searchPeople = mock<SearchPeopleUseCase>()
        val leftNames = mock<GetLeftGroupMemberNamesUseCase>()
        val removedFrom = mock<GetGroupsWeWereRemovedFromUseCase>()
        val profile = mock<GetUserProfileUseCase>()
        val hiddenCode = mock<MatchHiddenCodeUseCase>()
        runBlocking {
            whenever(recentContacts()).thenReturn(flowOf(emptyList()))
            whenever(searchPeople(any())).thenReturn(flowOf(emptyList()))
            whenever(searchMessages(any())).thenReturn(flowOf(found))
            whenever(leftNames()).thenReturn(flowOf(emptyMap()))
            whenever(removedFrom()).thenReturn(flowOf(emptySet()))
            whenever(profile()).thenReturn(GetUserProfileUseCase.Result.NoUser)
            whenever(hiddenCode(any())).thenReturn(false)
        }
        val hiddenReveal = HiddenReveal()
        val selectionFactory = ConversationSelectionFactory(
            mock(), mock(), change, mock(), mock(), hiddenCode, PinStepUp(mock()), mock(), mock(), Dispatchers.Unconfined, CoroutineScope(Dispatchers.Unconfined), ChatSpacing.None, ObserveChatSetupUseCase { flowOf(null) }, mock(), mock(),
        )
        val filter = FilterConversationsUseCase()
        return ChatsViewModel(
            profile,
            GetConversationsUseCase(repository),
            filter,
            SearchConversationsUseCase(filter),
            recentContacts,
            searchPeople,
            searchMessages,
            mock<GetConversationForContactUseCase>(),
            leftNames,
            removedFrom,
            navigation,
            NewConversationRoutes(navigation, mock<GlobalModalManager>(), mock(), PaywallGate.Open),
            hiddenCode,
            hiddenReveal,
            selectionFactory,
            PlatformCapabilities,
        )
    }

    private fun group(id: String, name: String, last: String): Conversation {
        val now = System.currentTimeMillis()
        return Conversation(
            id = id,
            name = name,
            participants = listOf(
                Participant("me", "Me", null, ParticipantRole.OWNER, now, true),
                Participant("friend", "Friend", null, ParticipantRole.MEMBER, now, false),
            ),
            lastMessage = Message("m$id", id, "me", last, now, MessageStatus.DELIVERED, MessageType.TEXT),
            unreadCount = 0,
            isPinned = false,
            createdAt = now,
            updatedAt = now,
            type = ConversationType.GROUP,
            status = ConversationStatus.ACTIVE,
            avatarUrl = null,
        )
    }
}
