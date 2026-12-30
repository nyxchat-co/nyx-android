package com.nyx.nyxchat.desktop

import androidx.compose.runtime.remember
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.lifecycle.SavedStateHandle
import com.nyx.nyxchat.domain.chats.usecase.GetConversationsUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.archive.ArchivedChatsViewModel
import com.nyx.nyxchat.ui.components.GlassScene
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.platform.BackHandlers
import com.nyx.nyxchat.ui.security.PinStepUp
import com.nyx.nyxchat.ui.selection.ConversationSelectionFactory
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.window.ArchivedListPane
import com.nyx.nyxchat.ui.window.WindowMenuHost
import com.nyx.nyxchat.ui.window.WindowMenuState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalTestApi::class)
class ArchivedListPaneTest {
    private val navigation = mock<NavigationHandler>()
    private var backs = 0

    private fun archive(body: ComposeUiTest.() -> Unit) = runComposeUiTest {
        val repository = mock<MessageRepository>()
        whenever(repository.getConversations()).thenReturn(flowOf(listOf(chat("1", "Old project", archived = true), chat("2", "Team Chat"))))
        val selection = ConversationSelectionFactory(
            mock(), mock(), mock(), mock(), mock(), mock(), PinStepUp(mock()), mock(), mock(), Dispatchers.Unconfined, CoroutineScope(Dispatchers.Unconfined),
        )
        val viewModel = ArchivedChatsViewModel(SavedStateHandle(), GetConversationsUseCase(repository), navigation, selection)
        setContent {
            MyApplicationTheme {
                GlassScene {
                    WindowMenuHost(remember { WindowMenuState() }) { ArchivedListPane(null, viewModel, closesOnEscape = true, onBack = { backs++ }) }
                }
            }
        }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Old project").fetchSemanticsNodes().isNotEmpty() }
        body()
    }

    @Test
    fun `the archive in the list's column holds the archived chats alone and opens one`() = archive {
        onNodeWithText("Team Chat").assertDoesNotExist()

        onNodeWithText("Old project").performClick()

        verify(navigation).navigate(eq(Destinations.chatRoute("1")), any())
    }

    @Test
    fun `Back and Escape leave the archive`() = archive {
        onNodeWithContentDescription("Go back").performClick()
        BackHandlers.dispatch()
        waitForIdle()

        assertEquals(2, backs)
    }

    private fun chat(id: String, name: String, archived: Boolean = false) = Conversation(
        id = id,
        name = name,
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0,
        updatedAt = 0,
        type = ConversationType.GROUP,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
        isArchived = archived,
    )
}
