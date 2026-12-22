package com.nyx.nyxchat.ui.share

import androidx.navigation.NavOptionsBuilder
import androidx.navigation.navOptions
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.chats.usecase.GetConversationsUseCase
import com.nyx.nyxchat.domain.conversation.usecase.OpenNoteToSelfUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.pay.PaywallGate
import com.nyx.nyxchat.domain.share.PendingShareStore
import com.nyx.nyxchat.domain.share.model.SharedContent
import com.nyx.nyxchat.domain.share.usecase.FilterShareTargetsUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.NewConversationRoutes
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.selection.SelectionTestRig
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Choosing a conversation in "Share to" hands the share to that chat and opens it. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ShareTargetViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val navigationHandler = mock<NavigationHandler>()
    private val getConversations = mock<GetConversationsUseCase>()
    private val openNote = mock<OpenNoteToSelfUseCase>()
    private val rig by lazy { SelectionTestRig(mainDispatcherRule.testDispatcher) }
    private val store = PendingShareStore()
    private val shared = SharedContent(media = listOf("content://media/external/images/1"), text = "look")

    private fun conversation(id: String, name: String, status: ConversationStatus = ConversationStatus.ACTIVE, type: ConversationType = ConversationType.GROUP) = Conversation(
        id = id,
        name = name,
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0,
        updatedAt = 0,
        type = type,
        status = status,
        avatarUrl = null,
    )

    private suspend fun viewModel(vararg conversations: Conversation): ShareTargetViewModel {
        whenever(getConversations.invoke()).thenReturn(flowOf(conversations.toList()))
        return ShareTargetViewModel(getConversations, FilterShareTargetsUseCase(), store, navigationHandler, NewConversationRoutes(navigationHandler, mock(), openNote, PaywallGate.Open), rig.factory)
    }

    @Test
    fun `should list only the conversations that can take the share`() = runTest {
        val vm = viewModel(
            conversation("a", "Family"),
            conversation("b", "Closed whistle", ConversationStatus.CLOSED, ConversationType.WHISTLE),
            conversation("c", "Waiting", ConversationStatus.PENDING),
        )
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoading)
        assertEquals(listOf("a"), vm.uiState.value.targets.chats.map { it.id })
        assertTrue(vm.uiState.value.targets.whistles.isEmpty())
    }

    @Test
    fun `should narrow the list by the search text`() = runTest {
        val vm = viewModel(conversation("a", "Family"), conversation("b", "Work"))
        advanceUntilIdle()

        vm.onQueryChanged("wor")
        advanceUntilIdle()

        assertEquals("wor", vm.uiState.value.query)
        assertEquals(listOf("b"), vm.uiState.value.targets.chats.map { it.id })
    }

    @Test
    fun `should hand the share to the chosen chat, open it in place of the picker, and send nothing`() = runTest {
        val vm = viewModel(conversation("a", "Family"), conversation("b", "Work"))
        advanceUntilIdle()
        store.offer(shared)

        vm.onTargetClicked("b")

        val options = argumentCaptor<NavOptionsBuilder.() -> Unit>()
        verify(navigationHandler).navigate(eq(Destinations.chatRoute("b")), options.capture())
        val leaving = navOptions(options.firstValue)
        assertEquals("the picker is replaced, so Back from the chat leaves for the list", Destinations.SHARE_TARGET, leaving.popUpToRoute)
        assertTrue(leaving.isPopUpToInclusive())
        assertNull("the picker no longer waits for a target", store.awaitingTarget.first())
        assertNull("another chat gets nothing", store.claim("a"))
        assertEquals(shared, store.claim("b"))
    }

    @Test
    fun `should leave the picker when the share is already gone`() = runTest {
        val vm = viewModel(conversation("a", "Family"))
        advanceUntilIdle()

        vm.onTargetClicked("a")

        verify(navigationHandler).navigateUp()
        verify(navigationHandler, never()).navigate(eq(Destinations.chatRoute("a")), org.mockito.kotlin.any())
    }

    @Test
    fun `should drop the share and go back when the user cancels`() = runTest {
        val vm = viewModel(conversation("a", "Family"))
        advanceUntilIdle()
        store.offer(shared)

        vm.onCancel()

        assertNull(store.awaitingTarget.first())
        assertFalse(store.chooseTarget("a"))
        verify(navigationHandler).navigateUp()
    }

    @Test
    fun `should ignore a second tap once a conversation was chosen`() = runTest {
        val vm = viewModel(conversation("a", "Family"), conversation("b", "Work"))
        advanceUntilIdle()
        store.offer(shared)

        vm.onTargetClicked("a")
        vm.onTargetClicked("b")

        verify(navigationHandler).navigate(eq(Destinations.chatRoute("a")), org.mockito.kotlin.any())
        verify(navigationHandler, never()).navigate(eq(Destinations.chatRoute("b")), org.mockito.kotlin.any())
        assertEquals(shared, store.claim("a"))
    }

    @Test
    fun `should create the note to self on pick and open it with the share`() = runTest {
        val note = Conversation.noteToSelf("note-1")
        whenever(openNote.invoke()).thenReturn(note)
        val vm = viewModel(conversation("a", "Family"))
        advanceUntilIdle()
        store.offer(shared)

        assertEquals(Conversation.NOTE_TO_SELF_STAND_IN_ID, vm.uiState.value.targets.note?.id)
        vm.onTargetClicked(Conversation.NOTE_TO_SELF_STAND_IN_ID)
        advanceUntilIdle()

        verify(navigationHandler).navigate(eq(Destinations.chatRoute("note-1")), org.mockito.kotlin.any())
        assertEquals(shared, store.claim("note-1"))
    }

    @Test
    fun `should not open a hidden note to self without the secret code`() = runTest {
        whenever(openNote.invoke()).thenReturn(Conversation.noteToSelf("note-1").copy(isHidden = true))
        val vm = viewModel()
        advanceUntilIdle()
        store.offer(shared)

        vm.onTargetClicked(Conversation.NOTE_TO_SELF_STAND_IN_ID)
        advanceUntilIdle()

        assertTrue(vm.selection.state.value.awaitingCode)
        verify(navigationHandler, never()).navigate(eq(Destinations.chatRoute("note-1")), org.mockito.kotlin.any())
        assertNull(store.claim("note-1"))
    }
}
