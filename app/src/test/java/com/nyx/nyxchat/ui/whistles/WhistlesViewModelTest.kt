package com.nyx.nyxchat.ui.whistles

import com.nyx.nyxchat.domain.chats.usecase.GetConversationsUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationAction
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.pay.PaywallGate
import com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.NewConversationRoutes
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.selection.SelectionTestRig
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

/**
 * Tests for the Whistles tab: which conversations reach the list, and the FAB's sheet. Where the
 * sheet's choices lead is pinned for both tabs in `NewConversationChoicesTest`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WhistlesViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val getConversationsUseCase: GetConversationsUseCase = mock()
    private val rig = SelectionTestRig(mainDispatcherRule.testDispatcher)
    private val navigationHandler: NavigationHandler = mock()

    private fun viewModel() = WhistlesViewModel(
        getConversationsUseCase = getConversationsUseCase,
        navigationHandler = navigationHandler,
        newConversationRoutes = NewConversationRoutes(navigationHandler, mock(), mock(), PaywallGate.Open),
        selectionFactory = rig.factory,
    )

    @Before
    fun setUp() = runTest {
        whenever(getConversationsUseCase()).thenReturn(flowOf(emptyList()))
    }

    @Test
    fun `should open the sheet from the FAB, and close it when dismissed`() = runTest {
        // Given
        val vm = viewModel()
        advanceUntilIdle()
        assertFalse(vm.uiState.first().showNewChatChooser)

        // When
        vm.onStartNewChat()

        // Then - the FAB asks, it does not go anywhere on its own
        assertTrue(vm.uiState.first().showNewChatChooser)
        verify(navigationHandler, never()).navigate(any(), any())

        // When
        vm.onNewChatChooserDismissed()

        // Then
        assertFalse(vm.uiState.first().showNewChatChooser)
    }

    @Test
    fun `should show loading, not the empty state, until the first load answers`() = runTest {
        // Given a load that has not answered yet
        whenever(getConversationsUseCase()).thenReturn(MutableSharedFlow())

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertTrue(state.isLoadingWhistles)
        assertFalse(state.shouldShowEmptyState)
    }

    @Test
    fun `should publish the first list together with the end of loading, without waiting for the search debounce`() = runTest {
        // Given
        val conversations = MutableSharedFlow<List<Conversation>>()
        whenever(getConversationsUseCase()).thenReturn(conversations)
        val vm = viewModel()
        runCurrent()

        // When the load answers, and no virtual time passes
        conversations.emit(listOf(conversation("w1", ConversationType.WHISTLE, "Demo News")))
        runCurrent()

        // Then the list is there and the empty state never had a frame
        val state = vm.uiState.first()
        assertFalse(state.isLoadingWhistles)
        assertFalse(state.shouldShowEmptyState)
        assertEquals(listOf("w1"), state.filteredWhistles.map { it.id })
    }

    @Test
    fun `should list only whistle conversations`() = runTest {
        // Given
        whenever(getConversationsUseCase()).thenReturn(
            flowOf(
                listOf(
                    conversation("w1", ConversationType.WHISTLE, "Demo News"),
                    conversation("d1", ConversationType.DIRECT, "Mark Anderson"),
                    conversation("g1", ConversationType.GROUP, "Weekend plans"),
                    conversation("w2", ConversationType.WHISTLE, "Watchdog", ConversationStatus.PENDING),
                ),
            ),
        )

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then
        assertEquals(listOf("w1", "w2"), vm.uiState.first().filteredWhistles.map { it.id })
    }

    @Test
    fun `should keep the status of each whistle so the row can label it`() = runTest {
        // Given
        whenever(getConversationsUseCase()).thenReturn(
            flowOf(
                listOf(
                    conversation("w1", ConversationType.WHISTLE, "Demo News", ConversationStatus.PENDING),
                    conversation("w2", ConversationType.WHISTLE, "Watchdog", ConversationStatus.CLOSED),
                ),
            ),
        )

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then
        val statuses = vm.uiState.first().filteredWhistles.associate { it.id to it.status }
        assertEquals(ConversationStatus.PENDING, statuses["w1"])
        assertEquals(ConversationStatus.CLOSED, statuses["w2"])
    }

    @Test
    fun `should list whistles of every status, not only active ones`() = runTest {
        // Given the three statuses a whistle can be in
        whenever(getConversationsUseCase()).thenReturn(
            flowOf(
                listOf(
                    conversation("w1", ConversationType.WHISTLE, "Demo News", ConversationStatus.PENDING),
                    conversation("w2", ConversationType.WHISTLE, "Watchdog", ConversationStatus.ACTIVE),
                    conversation("w3", ConversationType.WHISTLE, "Labour Bureau", ConversationStatus.CLOSED),
                ),
            ),
        )

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then nothing in the Whistles tab filters on status. A PENDING whistle is one the
        // organisation has not picked up yet and a CLOSED one is the record of a finished
        // report; hiding either would lose the conversation from the only tab that lists it.
        assertEquals(listOf("w1", "w2", "w3"), vm.uiState.first().filteredWhistles.map { it.id })
    }

    @Test
    fun `should publish the query the visible list was filtered with`() = runTest {
        // Given
        whenever(getConversationsUseCase()).thenReturn(
            flowOf(
                listOf(
                    conversation("w1", ConversationType.WHISTLE, "Demo News", ConversationStatus.PENDING),
                    conversation("w2", ConversationType.WHISTLE, "Watchdog", ConversationStatus.CLOSED),
                ),
            ),
        )
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onSearchActivated()
        vm.onSearchQueryChanged("watch")
        advanceUntilIdle()

        // Then the list and the search box agree — a CLOSED whistle is still searchable
        val state = vm.uiState.first()
        assertEquals("watch", state.searchQuery)
        assertTrue(state.isSearchActive)
        assertEquals(listOf("w2"), state.filteredWhistles.map { it.id })
    }

    @Test
    fun `should not read the user profile`() {
        // Given every constructor Hilt can build the ViewModel from
        val parameterTypes = WhistlesViewModel::class.java.declaredConstructors
            .flatMap { it.parameterTypes.toList() }

        // Then none of them accepts the profile use case: a whistle screen keeps the user's
        // display name out of scope (docs/protocols/whistles.md, "Handshake messages"). Plain Java reflection keeps this pin
        // free of a kotlin-reflect dependency.
        assertFalse(parameterTypes.any { it == GetUserProfileUseCase::class.java })
    }

    @Test
    fun `should open the conversation when a whistle row is tapped`() = runTest {
        // Given
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onWhistleClicked("w1")

        // Then
        verify(navigationHandler).navigate(eq(Destinations.chatRoute("w1")), any())
    }

    // Selection

    private fun whistles() = listOf(
        conversation("w1", ConversationType.WHISTLE, "Org one"),
        conversation("w2", ConversationType.WHISTLE, "Org two", status = ConversationStatus.CLOSED),
        conversation("w3", ConversationType.WHISTLE, "Org three"),
    )

    @Test
    fun `a long press on a whistle enters selection mode, and a tap then toggles instead of opening`() = runTest {
        whenever(getConversationsUseCase()).thenReturn(flowOf(whistles()))
        val vm = viewModel()
        advanceUntilIdle()

        vm.onWhistleLongPressed(whistles()[0])
        vm.onWhistleClicked("w3")

        assertEquals(setOf("w1", "w3"), vm.selection.state.value.selectedIds)
        verify(navigationHandler, never()).navigate(eq(Destinations.chatRoute("w3")), any())
    }

    @Test
    fun `a selection of whistles offers close, mute, hide and delete, and no pin`() = runTest {
        whenever(getConversationsUseCase()).thenReturn(flowOf(whistles()))
        val vm = viewModel()
        advanceUntilIdle()

        vm.onWhistleLongPressed(whistles()[0])

        val actions = vm.selection.state.value.actions
        assertTrue(ConversationAction.CLOSE_WHISTLE in actions)
        assertTrue(ConversationAction.MUTE in actions)
        assertTrue(ConversationAction.HIDE in actions)
        assertTrue(ConversationAction.DELETE in actions)
        assertFalse(ConversationAction.PIN in actions)
    }

    @Test
    fun `select all selects every whistle in the list`() = runTest {
        whenever(getConversationsUseCase()).thenReturn(flowOf(whistles()))
        val vm = viewModel()
        advanceUntilIdle()

        vm.onWhistleLongPressed(whistles()[0])
        vm.onSelectAllClicked()

        assertEquals(setOf("w1", "w2", "w3"), vm.selection.state.value.selectedIds)
    }

    @Test
    fun `close asks the confirmation once and closes only the open whistles`() = runTest {
        whenever(getConversationsUseCase()).thenReturn(flowOf(whistles()))
        val vm = viewModel()
        advanceUntilIdle()
        vm.onWhistleLongPressed(whistles()[0])
        vm.onSelectAllClicked()

        vm.selection.onAction(ConversationAction.CLOSE_WHISTLE)
        advanceUntilIdle()
        verifyNoInteractions(rig.closeWhistle)
        vm.selection.onConfirm()
        advanceUntilIdle()

        verify(rig.closeWhistle).invoke(eq("w1"), any())
        verify(rig.closeWhistle).invoke(eq("w3"), any())
        verify(rig.closeWhistle, never()).invoke(eq("w2"), any())
    }

    @Test
    fun `a whistle that leaves the list leaves the selection`() = runTest {
        val rows = kotlinx.coroutines.flow.MutableStateFlow(whistles())
        whenever(getConversationsUseCase()).thenReturn(rows)
        val vm = viewModel()
        advanceUntilIdle()
        vm.onWhistleLongPressed(whistles()[0])

        rows.value = whistles().drop(1)
        advanceUntilIdle()

        assertFalse(vm.selection.state.value.isSelecting)
    }

    private fun conversation(
        id: String,
        type: ConversationType,
        name: String,
        status: ConversationStatus = ConversationStatus.ACTIVE,
    ) = Conversation(
        id = id,
        name = name,
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = type,
        status = status,
        avatarUrl = null,
        orgId = if (type == ConversationType.WHISTLE) "org_$id" else null,
    )
}
