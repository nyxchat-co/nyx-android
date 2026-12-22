package com.nyx.nyxchat.ui.hidden

import com.nyx.nyxchat.domain.chats.usecase.GetHiddenConversationsUseCase
import com.nyx.nyxchat.domain.hidden.HiddenReveal
import com.nyx.nyxchat.domain.model.ConversationAction
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.selection.SelectionTestRig
import com.nyx.nyxchat.ui.selection.selectionConversation
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * The hidden list: it reads the hidden conversations only while the secret code has revealed
 * them, offers unhide in place of hide, and closes itself when the reveal ends.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HiddenChatsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val hidden = MutableStateFlow(
        listOf(
            selectionConversation("h1", hidden = true),
            selectionConversation("h2", hidden = true),
        ),
    )
    private val getHidden: GetHiddenConversationsUseCase = mock()
    private val navigationHandler: NavigationHandler = mock()
    private val reveal = HiddenReveal()
    private val rig = SelectionTestRig(mainDispatcherRule.testDispatcher)

    private fun viewModel(): HiddenChatsViewModel {
        kotlinx.coroutines.runBlocking { whenever(getHidden()).thenReturn(hidden) }
        return HiddenChatsViewModel(getHidden, reveal, navigationHandler, rig.factory)
    }

    @Test
    fun `while revealed it lists the hidden conversations`() = runTest {
        reveal.reveal()
        val vm = viewModel()
        advanceUntilIdle()

        assertEquals(listOf("h1", "h2"), vm.uiState.value.conversations.map { it.id })
        assertFalse(vm.uiState.value.isLoading)
    }

    @Test
    fun `without a reveal it shows nothing and closes itself back to the chat list`() = runTest {
        val vm = viewModel()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.conversations.isEmpty())
        verify(navigationHandler).popUpTo(Destinations.HIDDEN_CHATS, true)
    }

    @Test
    fun `when the reveal ends the list is emptied, the selection ends and the screen closes`() = runTest {
        reveal.reveal()
        val vm = viewModel()
        advanceUntilIdle()
        vm.onConversationLongPressed(vm.uiState.value.conversations[0])
        assertTrue(vm.selection.state.value.isSelecting)

        reveal.conceal()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.conversations.isEmpty())
        assertFalse(vm.selection.state.value.isSelecting)
        verify(navigationHandler).popUpTo(Destinations.HIDDEN_CHATS, true)
    }

    @Test
    fun `back ends the reveal, so the next visit needs the code again`() = runTest {
        reveal.reveal()
        val vm = viewModel()
        advanceUntilIdle()

        vm.onBackClicked()

        assertFalse(reveal.revealed.value)
    }

    @Test
    fun `a tap opens the chat, and toggles the row while selecting`() = runTest {
        reveal.reveal()
        val vm = viewModel()
        advanceUntilIdle()

        vm.onConversationClicked("h1")
        verify(navigationHandler).navigate(eq(Destinations.chatRoute("h1")), any())

        vm.onConversationLongPressed(vm.uiState.value.conversations[0])
        vm.onConversationClicked("h2")

        assertEquals(setOf("h1", "h2"), vm.selection.state.value.selectedIds)
        verify(navigationHandler, never()).navigate(eq(Destinations.chatRoute("h2")), any())
    }

    @Test
    fun `the selection offers unhide in place of hide, and unhide reveals the chosen rows without a PIN`() = runTest {
        reveal.reveal()
        val vm = viewModel()
        advanceUntilIdle()
        vm.onConversationLongPressed(vm.uiState.value.conversations[0])
        vm.onSelectAllClicked()

        val actions = vm.selection.state.value.actions
        assertTrue(ConversationAction.UNHIDE in actions)
        assertFalse(ConversationAction.HIDE in actions)

        vm.selection.onAction(ConversationAction.UNHIDE)
        advanceUntilIdle()

        org.mockito.kotlin.verifyBlocking(rig.change) { hide(listOf("h1", "h2"), false) }
        assertEquals(null, vm.selection.stepUp.state.value)
    }

    @Test
    fun `a hidden conversation unhidden leaves the list as the flow drops it`() = runTest {
        reveal.reveal()
        val vm = viewModel()
        advanceUntilIdle()
        vm.onConversationLongPressed(vm.uiState.value.conversations[0])

        hidden.value = hidden.value.drop(1)
        advanceUntilIdle()

        assertEquals(listOf("h2"), vm.uiState.value.conversations.map { it.id })
        assertFalse("the dropped row leaves the selection", vm.selection.state.value.isSelecting)
    }
}
