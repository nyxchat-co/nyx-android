package com.nyx.nyxchat.desktop

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import com.nyx.nyxchat.desktop.shell.TwoPaneShell
import com.nyx.nyxchat.domain.devices.PlatformCapabilities
import com.nyx.nyxchat.domain.chats.usecase.FilterConversationsUseCase
import com.nyx.nyxchat.domain.chats.usecase.GetConversationsUseCase
import com.nyx.nyxchat.domain.chats.usecase.SearchConversationsUseCase
import com.nyx.nyxchat.domain.conversation.usecase.GetConversationForContactUseCase
import com.nyx.nyxchat.domain.group.usecase.GetGroupsWeWereRemovedFromUseCase
import com.nyx.nyxchat.domain.group.usecase.GetLeftGroupMemberNamesUseCase
import com.nyx.nyxchat.domain.hidden.HiddenReveal
import com.nyx.nyxchat.domain.hidden.usecase.MatchHiddenCodeUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.pay.PaywallGate
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.tor.usecase.GetRebindProgressUseCase
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.search.usecase.GetRecentContactsUseCase
import com.nyx.nyxchat.domain.search.usecase.SearchMessagesUseCase
import com.nyx.nyxchat.domain.search.usecase.SearchPeopleUseCase
import com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase
import com.nyx.nyxchat.ui.NewConversationRoutes
import com.nyx.nyxchat.ui.chats.ChatMoveBannerViewModel
import com.nyx.nyxchat.ui.chats.ChatsScreen
import com.nyx.nyxchat.ui.chats.ChatsViewModel
import com.nyx.nyxchat.ui.components.GlassScene
import com.nyx.nyxchat.ui.modal.GlobalModalManager
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.security.PinStepUp
import com.nyx.nyxchat.ui.selection.ConversationSelectionFactory
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class ChatsScreenRenderTest {
    @Test
    fun `the chat list shows the conversations of the repository in the left pane`() = runComposeUiTest {
        val viewModel = viewModelOver(listOf(group("1", "Team Chat", "Hello there!"), group("2", "Reading Club", "See you at six")))

        setContent {
            MyApplicationTheme {
                GlassScene {
                    TwoPaneShell(list = { ChatsScreen(viewModel = viewModel, moveBanner = moveBanner()) }, pane = {}, showList = flowOf())
                }
            }
        }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Team Chat").fetchSemanticsNodes().isNotEmpty() }

        onNodeWithText("Team Chat").assertExists()
        onNodeWithText("Reading Club").assertExists()
    }

    private fun moveBanner() = ChatMoveBannerViewModel(mock<GetRebindProgressUseCase>(), mock<MaxAnonymityMode>())

    private fun viewModelOver(conversations: List<Conversation>): ChatsViewModel {
        val repository = mock<MessageRepository>()
        whenever(repository.getConversations()).thenReturn(flowOf(conversations))
        val navigation = mock<NavigationHandler>()
        val recentContacts = mock<GetRecentContactsUseCase>()
        val searchPeople = mock<SearchPeopleUseCase>()
        val searchMessages = mock<SearchMessagesUseCase>()
        val leftNames = mock<GetLeftGroupMemberNamesUseCase>()
        val removedFrom = mock<GetGroupsWeWereRemovedFromUseCase>()
        val profile = mock<GetUserProfileUseCase>()
        val hiddenCode = mock<MatchHiddenCodeUseCase>()
        runBlocking {
            whenever(recentContacts()).thenReturn(flowOf(emptyList()))
            whenever(searchPeople(any())).thenReturn(flowOf(emptyList()))
            whenever(searchMessages(any())).thenReturn(flowOf(emptyList()))
            whenever(leftNames()).thenReturn(flowOf(emptyMap()))
            whenever(removedFrom()).thenReturn(flowOf(emptySet()))
            whenever(profile()).thenReturn(GetUserProfileUseCase.Result.NoUser)
            whenever(hiddenCode(any())).thenReturn(false)
        }
        val hiddenReveal = HiddenReveal()
        val selectionFactory = ConversationSelectionFactory(
            mock(), mock(), mock(), mock(), mock(), hiddenCode, PinStepUp(mock()), mock(), mock(), Dispatchers.Unconfined, CoroutineScope(Dispatchers.Unconfined),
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
