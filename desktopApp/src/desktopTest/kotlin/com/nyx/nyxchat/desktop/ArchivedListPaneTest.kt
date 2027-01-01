package com.nyx.nyxchat.desktop

import com.nyx.nyxchat.domain.devices.ObserveChatSetupUseCase
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.lifecycle.SavedStateHandle
import com.nyx.nyxchat.domain.chats.usecase.GetConversationsUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.desktop.shell.onEscape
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
import kotlin.test.assertFalse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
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
    private val chats = MutableStateFlow(listOf(chat("1", "Old project", archived = true), chat("2", "Team Chat")))
    private var shown by mutableStateOf(true)
    private lateinit var viewModel: ArchivedChatsViewModel

    private fun archive(body: ComposeUiTest.() -> Unit) = runComposeUiTest {
        val repository = mock<MessageRepository>()
        whenever(repository.getConversations()).thenReturn(chats)
        val selection = ConversationSelectionFactory(
            mock(), mock(), mock(), mock(), mock(), mock(), PinStepUp(mock()), mock(), mock(), Dispatchers.Unconfined, CoroutineScope(Dispatchers.Unconfined), ChatSpacing.None, ObserveChatSetupUseCase { flowOf(null) }, mock(), mock(),
        )
        viewModel = ArchivedChatsViewModel(SavedStateHandle(), GetConversationsUseCase(repository), navigation, selection)
        setContent {
            MyApplicationTheme {
                GlassScene {
                    Box(Modifier.onEscape { BackHandlers.dispatch() }) {
                        WindowMenuHost(remember { WindowMenuState() }) { if (shown) ArchivedListPane(null, viewModel, closesOnEscape = true, onBack = { backs++ }) }
                    }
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
        onRoot().performKeyInput { pressKey(Key.Escape) }
        onNodeWithContentDescription("Go back").performClick()
        waitForIdle()

        assertEquals(2, backs)
    }

    @Test
    fun `Escape ends a selection and then leaves`() = archive {
        runOnIdle { viewModel.onConversationLongPressed(chats.value.first()) }
        waitForIdle()

        onRoot().performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        onRoot().performKeyInput { pressKey(Key.Escape) }

        assertFalse(viewModel.selection.state.value.isSelecting)
        assertEquals(1, backs)
    }

    @Test
    fun `an archive left by any way keeps no selection`() = archive {
        runOnIdle { viewModel.onConversationLongPressed(chats.value.first()) }
        waitForIdle()

        shown = false
        waitForIdle()

        assertFalse(viewModel.selection.state.value.isSelecting)
    }

    @Test
    fun `a row menu closes when the rows move`() = archive {
        onNodeWithText("Old project").performMouseInput { rightClick() }
        onNodeWithText("Delete").assertExists()

        chats.value = listOf(chat("3", "Newer", archived = true)) + chats.value
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Newer").fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()

        onNodeWithText("Delete").assertDoesNotExist()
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
