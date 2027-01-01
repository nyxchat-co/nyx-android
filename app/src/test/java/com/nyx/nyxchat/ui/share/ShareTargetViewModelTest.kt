package com.nyx.nyxchat.ui.share

import androidx.navigation.NavOptionsBuilder
import androidx.navigation.navOptions
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import com.nyx.nyxchat.domain.chats.usecase.GetConversationsUseCase
import com.nyx.nyxchat.domain.conversation.usecase.OpenNoteToSelfUseCase
import com.nyx.nyxchat.domain.devices.ChatSetups
import com.nyx.nyxchat.domain.devices.ObserveChatSetupUseCase
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.pay.PaywallGate
import com.nyx.nyxchat.domain.share.PendingShareStore
import com.nyx.nyxchat.domain.share.model.SharedContent
import com.nyx.nyxchat.domain.share.usecase.FilterShareTargetsUseCase
import com.nyx.nyxchat.domain.share.usecase.ShareToChatsParams
import com.nyx.nyxchat.domain.share.usecase.ShareToChatsResult
import com.nyx.nyxchat.domain.share.usecase.ShareToChatsUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.NewConversationRoutes
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.selection.SelectionTestRig
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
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
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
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
    private val shareToChats = mock<ShareToChatsUseCase>()
    private val notifier = mock<InAppNotifier>()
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

    /** The chats this device cannot write in yet. */
    private var notReady = emptySet<String>()

    private val setups = object : ChatSetups {
        override fun observe(conversationId: String) = flowOf(null)
        override fun observeNotReady() = flowOf(notReady)
    }

    private suspend fun viewModel(vararg conversations: Conversation): ShareTargetViewModel {
        whenever(getConversations.invoke()).thenReturn(flowOf(conversations.toList()))
        return ShareTargetViewModel(getConversations, FilterShareTargetsUseCase(), store, navigationHandler, NewConversationRoutes(navigationHandler, mock(), openNote, PaywallGate.Open), openNote, shareToChats, notifier, rig.factory, ObserveChatSetupUseCase(setups))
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
    fun `should offer no chat that this device cannot write in yet`() = runTest {
        notReady = setOf("waits")
        val vm = viewModel(conversation("a", "Family"), conversation("waits", "Work"))
        advanceUntilIdle()

        assertEquals(listOf("a"), vm.uiState.value.targets.chats.map { it.id })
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
        advanceUntilIdle()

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
        verify(navigationHandler, never()).navigate(eq(Destinations.chatRoute("a")), any())
        verify(notifier).error(R.string.share_error_cannot_share)
    }

    @Test
    fun `should drop the share and go back when the user cancels`() = runTest {
        val vm = viewModel(conversation("a", "Family"))
        advanceUntilIdle()
        store.offer(shared)

        vm.onCancel()

        assertNull(store.awaitingTarget.first())
        assertFalse(store.chooseTarget(shared, "a"))
        verify(navigationHandler).navigateUp()
    }

    @Test
    fun `should ignore a second tap once a conversation was chosen`() = runTest {
        val vm = viewModel(conversation("a", "Family"), conversation("b", "Work"))
        advanceUntilIdle()
        store.offer(shared)
        advanceUntilIdle()

        vm.onTargetClicked("a")
        vm.onTargetClicked("b")

        verify(navigationHandler).navigate(eq(Destinations.chatRoute("a")), any())
        verify(navigationHandler, never()).navigate(eq(Destinations.chatRoute("b")), any())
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

        verify(navigationHandler).navigate(eq(Destinations.chatRoute("note-1")), any())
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
        verify(navigationHandler, never()).navigate(eq(Destinations.chatRoute("note-1")), any())
        assertNull(store.claim("note-1"))
    }

    private fun navigatedToAChat() {
        verify(navigationHandler, never()).navigate(any<String>(), any())
    }

    @Test
    fun `should start a selection by a long press, then add and remove by short taps without opening a chat`() = runTest {
        val vm = viewModel(conversation("a", "Family"), conversation("b", "Work"))
        advanceUntilIdle()
        store.offer(shared)

        vm.onTargetSelected("a")
        vm.onTargetClicked("b")
        assertEquals(setOf("a", "b"), vm.uiState.value.selectedIds)

        vm.onTargetClicked("a")
        vm.onTargetClicked("b")

        assertEquals(emptySet<String>(), vm.uiState.value.selectedIds)
        navigatedToAChat()
    }

    @Test
    fun `should select only chats that take a share, and at most ten`() = runTest {
        val chats = (1..11).map { conversation("c$it", "Chat $it") }
        val vm = viewModel(*chats.toTypedArray(), conversation("w", "Org", type = ConversationType.WHISTLE))
        advanceUntilIdle()
        store.offer(shared)

        vm.onTargetSelected("w")
        assertEquals("a whistle takes a share only alone", emptySet<String>(), vm.uiState.value.selectedIds)

        chats.forEach { vm.onTargetSelected(it.id) }
        vm.onTargetClicked("w")

        assertEquals(chats.take(10).map { it.id }.toSet(), vm.uiState.value.selectedIds)
        navigatedToAChat()
    }

    @Test
    fun `should ask the secret code before a hidden note to self is selected`() = runTest {
        whenever(openNote.invoke()).thenReturn(Conversation.noteToSelf("note-1").copy(isHidden = true))
        val vm = viewModel(conversation("a", "Family"))
        advanceUntilIdle()
        store.offer(shared)
        advanceUntilIdle()
        vm.onTargetSelected("a")

        vm.onTargetClicked(Conversation.NOTE_TO_SELF_STAND_IN_ID)
        advanceUntilIdle()
        assertTrue(vm.selection.state.value.awaitingCode)
        assertEquals(setOf("a"), vm.uiState.value.selectedIds)

        vm.selection.onCode(SelectionTestRig.CODE)
        advanceUntilIdle()

        assertEquals(setOf("a", Conversation.NOTE_TO_SELF_STAND_IN_ID), vm.uiState.value.selectedIds)
        navigatedToAChat()
    }

    @Test
    fun `should open the one selected chat with the share, its text as left in the field`() = runTest {
        val vm = viewModel(conversation("a", "Family"), conversation("b", "Work"))
        advanceUntilIdle()
        store.offer(shared)
        advanceUntilIdle()
        vm.onTargetSelected("a")
        vm.onTextChanged("look at this")

        vm.onSend()
        advanceUntilIdle()

        verify(navigationHandler).navigate(eq(Destinations.chatRoute("a")), any())
        assertEquals(shared.copy(text = "look at this"), store.claim("a"))
        verifyNoInteractions(shareToChats)
    }

    @Test
    fun `should send to every selected chat once, however often the button is tapped, and open none`() = runTest {
        whenever(openNote.invoke()).thenReturn(Conversation.noteToSelf("note-1"))
        whenever(shareToChats.invoke(any())).thenReturn(ShareToChatsResult(listOf("a", "note-1"), emptyList()))
        val vm = viewModel(conversation("a", "Family"))
        advanceUntilIdle()
        store.offer(shared)
        advanceUntilIdle()
        vm.onTargetSelected("a")
        vm.onTargetSelected(Conversation.NOTE_TO_SELF_STAND_IN_ID)
        advanceUntilIdle()

        vm.onSend()
        vm.onSend()
        vm.onTargetClicked("a")
        advanceUntilIdle()

        verify(shareToChats).invoke(ShareToChatsParams(shared, "look", listOf("a", "note-1")))
        verify(notifier).info(R.string.forward_started)
        verify(notifier, never()).error(R.string.share_error_cannot_share)
        verify(navigationHandler).navigateUp()
        navigatedToAChat()
    }

    @Test
    fun `should say why a send was refused, keep the selection, and keep quiet when the lock refused it`() = runTest {
        val refusals = listOf(
            AppError.ValidationError("x", field = ShareToChatsUseCase.FIELD_TEXT) to R.string.error_message_too_long,
            AppError.ValidationError("x", field = ShareToChatsUseCase.FIELD_TOO_LARGE) to R.string.attachment_error_too_large,
            AppError.ValidationError("x", field = ShareToChatsUseCase.FIELD_ITEMS) to R.string.share_error_cannot_share,
            KeyGateClosedException(KeyGate.Site.DATABASE_PASSPHRASE) to null,
        )
        val vm = viewModel(conversation("a", "Family"), conversation("b", "Work"))
        advanceUntilIdle()
        store.offer(shared)
        advanceUntilIdle()
        vm.onTargetSelected("a")
        vm.onTargetSelected("b")

        refusals.forEach { (failure, message) ->
            whenever(shareToChats.invoke(any())).thenAnswer { throw failure }
            vm.onSend()
            advanceUntilIdle()

            assertEquals(message, vm.uiState.value.errorRes)
            assertFalse(vm.uiState.value.isSending)
            assertEquals(setOf("a", "b"), vm.uiState.value.selectedIds)
        }
        verify(navigationHandler, never()).navigateUp()
    }

    @Test
    fun `should say a send went nowhere when the share expired, and leave once`() = runTest {
        whenever(shareToChats.invoke(any())).thenAnswer {
            store.cancel()
            null
        }
        val vm = viewModel(conversation("a", "Family"), conversation("b", "Work"))
        advanceUntilIdle()
        store.offer(shared)
        advanceUntilIdle()
        vm.onTargetSelected("a")
        vm.onTargetSelected("b")

        vm.onSend()
        advanceUntilIdle()

        verify(notifier).error(R.string.share_error_cannot_share)
        verify(navigationHandler).navigateUp()
    }

    @Test
    fun `should go up once when Back comes while the items are looked at`() = runTest {
        val looked = CompletableDeferred<Unit>()
        whenever(shareToChats.invoke(any())).doSuspendableAnswer {
            looked.await()
            null
        }
        val vm = viewModel(conversation("a", "Family"), conversation("b", "Work"))
        advanceUntilIdle()
        store.offer(shared)
        advanceUntilIdle()
        vm.onTargetSelected("a")
        vm.onTargetSelected("b")
        vm.onSend()
        advanceUntilIdle()

        vm.onCancel()
        vm.onCancel()
        looked.complete(Unit)
        advanceUntilIdle()

        verify(navigationHandler).navigateUp()
        verify(notifier, never()).error(R.string.share_error_cannot_share)
    }

    @Test
    fun `should leave the selection on Back and keep the share`() = runTest {
        val vm = viewModel(conversation("a", "Family"))
        advanceUntilIdle()
        store.offer(shared)
        vm.onTargetSelected("a")

        vm.onCancel()

        assertEquals(emptySet<String>(), vm.uiState.value.selectedIds)
        assertEquals(shared, store.awaitingTarget.first())
        verify(navigationHandler, never()).navigateUp()
    }

    @Test
    fun `should start over when a second share replaces the one being placed`() = runTest {
        val vm = viewModel(conversation("a", "Family"), conversation("b", "Work"))
        advanceUntilIdle()
        store.offer(shared)
        advanceUntilIdle()
        vm.onTargetSelected("a")
        vm.onTargetSelected("b")
        vm.onTextChanged("for these two")

        store.offer(SharedContent(text = "something else"))
        advanceUntilIdle()

        assertEquals("chats picked for one thing never get another", emptySet<String>(), vm.uiState.value.selectedIds)
        assertEquals("something else", vm.uiState.value.text)
    }
}
