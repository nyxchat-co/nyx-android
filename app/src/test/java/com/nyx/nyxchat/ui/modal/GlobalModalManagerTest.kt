package com.nyx.nyxchat.ui.modal

import android.util.Log
import androidx.navigation.NavOptionsBuilder
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.group.usecase.AcceptGroupInviteUseCase
import com.nyx.nyxchat.domain.group.usecase.CreateGroupUseCase
import com.nyx.nyxchat.domain.group.usecase.GetPendingGroupInvitesUseCase
import com.nyx.nyxchat.domain.group.usecase.RejectGroupInviteUseCase
import com.nyx.nyxchat.domain.invite.model.ConnectionInvitation
import com.nyx.nyxchat.domain.invite.model.InvitationRejectionReason
import com.nyx.nyxchat.domain.invite.usecase.AcceptInvitationUseCase
import com.nyx.nyxchat.domain.invite.usecase.DismissPendingInvitationUseCase
import com.nyx.nyxchat.domain.invite.usecase.GenerateInviteQrCodeWithRetryUseCase
import com.nyx.nyxchat.domain.invite.usecase.ObservePendingInvitationsUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.IncomingGroupInvite
import com.nyx.nyxchat.domain.push.model.DistributorConsentRequest
import com.nyx.nyxchat.domain.push.model.GooglePush
import com.nyx.nyxchat.domain.push.repository.DistributorConsentRepository
import com.nyx.nyxchat.domain.push.usecase.ApproveDistributorUseCase
import com.nyx.nyxchat.domain.push.usecase.DeclineDistributorUseCase
import com.nyx.nyxchat.domain.push.usecase.ObserveDistributorConsentUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.navigation.NavigationEvent
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.navigation.handleNavigationEvent
import com.nyx.nyxchat.ui.navigation.screenRoutes
import com.nyx.nyxchat.ui.navigation.testNavController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * Unit tests for GlobalModalManager
 * Tests modal state management and business logic
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GlobalModalManagerTest {

    @Mock
    private lateinit var acceptInvitationUseCase: AcceptInvitationUseCase

    @Mock
    private lateinit var generateInviteQrCodeWithRetryUseCase: GenerateInviteQrCodeWithRetryUseCase

    @Mock
    private lateinit var createGroupUseCase: CreateGroupUseCase

    @Mock
    private lateinit var acceptGroupInviteUseCase: AcceptGroupInviteUseCase

    @Mock
    private lateinit var rejectGroupInviteUseCase: RejectGroupInviteUseCase

    @Mock
    private lateinit var getPendingGroupInvitesUseCase: GetPendingGroupInvitesUseCase

    @Mock
    private lateinit var observePendingInvitationsUseCase: ObservePendingInvitationsUseCase

    @Mock
    private lateinit var dismissPendingInvitationUseCase: DismissPendingInvitationUseCase

    @Mock
    private lateinit var distributorConsent: DistributorConsentRepository

    private val consentRequest = MutableStateFlow<DistributorConsentRequest?>(null)

    /** The stored connection invitations, as the repository emits them. */
    private val storedInvitations = MutableStateFlow<List<ConnectionInvitation>>(emptyList())

    private val locked = MutableStateFlow(false)

    @Mock
    private lateinit var authenticationStateManager: AuthenticationStateManager

    @Mock
    private lateinit var navigationHandler: NavigationHandler

    private lateinit var globalModalManager: GlobalModalManager
    private val testDispatcher = StandardTestDispatcher()

    private companion object {
        const val GROUP_ID = "group-1"
        const val INVITE_ID = "invite-1"
        const val CONVERSATION_ID = "conversation-1"
    }

    private fun connectionInvitation(inviteId: String = "invite-123") = ConnectionInvitation(
        inviteId = inviteId,
        senderName = "Jacob Jones",
        senderDid = "did:example:jacob",
        receiverDid = "did:example:sara",
        timestamp = System.currentTimeMillis(),
    )

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        Dispatchers.setMain(testDispatcher)
        whenever(distributorConsent.request).thenReturn(consentRequest)
        globalModalManager = createManager()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /**
     * Builds a manager. The pending-invite stream and the auth flags have to be stubbed before
     * construction — the constructor starts collecting them.
     */
    private fun createManager(
        pendingInvites: List<IncomingGroupInvite> = emptyList(),
        isAuthenticated: Boolean = true,
        isSetupCompleted: Boolean = true,
    ): GlobalModalManager {
        whenever(getPendingGroupInvitesUseCase()).thenReturn(flowOf(pendingInvites))
        whenever(observePendingInvitationsUseCase()).thenReturn(storedInvitations)
        whenever(authenticationStateManager.isAuthenticated).thenReturn(MutableStateFlow(isAuthenticated))
        whenever(authenticationStateManager.isSetupCompleted).thenReturn(MutableStateFlow(isSetupCompleted))
        whenever(authenticationStateManager.isLocked).thenReturn(locked)
        return managerOver(authenticationStateManager)
    }

    @Test
    fun `showInviteModal updates state correctly`() = runTest {
        // When
        globalModalManager.showInviteModal("John Doe")
        advanceUntilIdle()

        // Then
        val state = globalModalManager.inviteModalState.first()
        assertTrue("Modal should be visible", state.isVisible)
        assertEquals("John Doe", state.contactName)
        assertEquals("JD", state.profileInitials)
        assertNull("No error when showing modal", state.error)
    }

    @Test
    fun `hideInviteModal resets state`() = runTest {
        // Given - show modal first
        globalModalManager.showInviteModal("John Doe")
        advanceUntilIdle()

        // When
        globalModalManager.hideInviteModal()
        advanceUntilIdle()

        // Then
        val state = globalModalManager.inviteModalState.first()
        assertFalse("Modal should not be visible", state.isVisible)
        assertEquals("", state.contactName)
        assertEquals("", state.profileInitials)
        assertFalse("Should not be loading", state.isLoading)
        assertNull("No error after hiding", state.error)
    }

    @Test
    fun `updateContactName updates name and initials`() = runTest {
        // Given
        globalModalManager.showInviteModal("Initial Name")
        advanceUntilIdle()

        // When
        globalModalManager.updateContactName("Jane Smith")
        advanceUntilIdle()

        // Then
        val state = globalModalManager.inviteModalState.first()
        assertEquals("Jane Smith", state.contactName)
        assertEquals("JS", state.profileInitials)
        assertNull("Error should be cleared", state.error)
    }

    @Test
    fun `generateInitials works correctly for various inputs`() = runTest {
        val testCases = mapOf(
            "John Doe" to "JD",
            "Jane" to "JA",
            "A" to "A",
            "John Middle Doe" to "JM", // Takes first two words
            "john doe" to "JD", // Handles lowercase
            "  Spaced  Name  " to "SN", // Handles extra spaces
            "" to "",
            "   " to "",
        )

        testCases.forEach { (input, expected) ->
            // When
            globalModalManager.updateContactName(input)
            advanceUntilIdle()

            // Then
            val state = globalModalManager.inviteModalState.first()
            assertEquals("Initials for '$input'", expected, state.profileInitials)
        }
    }

    // Accept Invitation Modal Tests

    @Test
    fun `showAcceptInvitationModal updates state correctly`() = runTest {
        // Given
        val invitation = ConnectionInvitation(
            inviteId = "invite-123",
            senderName = "Jacob Jones",
            senderDid = "did:example:jacob",
            receiverDid = "did:example:sara",
            timestamp = System.currentTimeMillis(),
        )

        // When
        globalModalManager.showAcceptInvitationModal(invitation)
        advanceUntilIdle()

        // Then
        val state = globalModalManager.acceptInvitationModalState.first()
        assertTrue("Modal should be visible", state.isVisible)
        assertEquals(invitation, state.invitation)
        assertEquals("JJ", state.profileInitials)
        assertNull("No error when showing modal", state.error)
    }

    @Test
    fun `hideAcceptInvitationModal resets state`() = runTest {
        // Given - show modal first
        val invitation = ConnectionInvitation(
            inviteId = "invite-123",
            senderName = "Jacob Jones",
            senderDid = "did:example:jacob",
            receiverDid = "did:example:sara",
            timestamp = System.currentTimeMillis(),
        )
        globalModalManager.showAcceptInvitationModal(invitation)
        advanceUntilIdle()

        // When
        globalModalManager.hideAcceptInvitationModal()
        advanceUntilIdle()

        // Then
        val state = globalModalManager.acceptInvitationModalState.first()
        assertFalse("Modal should not be visible", state.isVisible)
        assertNull("No invitation after hiding", state.invitation)
        assertEquals("", state.profileInitials)
        assertFalse("Should not be loading", state.isLoading)
        assertNull("No error after hiding", state.error)
    }

    @Test
    fun `successful acceptInvitation hides modal`() = runTest {
        // Given
        val invitation = ConnectionInvitation(
            inviteId = "invite-123",
            senderName = "Jacob Jones",
            senderDid = "did:example:jacob",
            receiverDid = "did:example:sara",
            timestamp = System.currentTimeMillis(),
        )
        globalModalManager.showAcceptInvitationModal(invitation)
        whenever(acceptInvitationUseCase(any()))
            .thenReturn(AcceptInvitationUseCase.Result.Success("connection-456"))
        advanceUntilIdle()

        // When
        globalModalManager.acceptInvitation()
        advanceUntilIdle()

        // Then
        val state = globalModalManager.acceptInvitationModalState.first()
        assertFalse("Modal should be hidden after success", state.isVisible)

        // Verify the use case was called with correct parameters
        verify(acceptInvitationUseCase).invoke(
            org.mockito.kotlin.argThat { request ->
                request.inviteId == "invite-123" &&
                    request.senderDid == "did:example:jacob"
            },
        )
    }

    @Test
    fun `should not open the new conversation when the app locked while the invitation was accepted`() = runTest {
        globalModalManager.showAcceptInvitationModal(connectionInvitation())
        whenever(acceptInvitationUseCase(any()))
            .thenReturn(AcceptInvitationUseCase.Result.Success(CONVERSATION_ID))
        advanceUntilIdle()
        locked.value = true

        globalModalManager.acceptInvitation()
        advanceUntilIdle()

        verify(navigationHandler, never()).navigate(any(), any())
    }

    @Test
    fun `should open the new conversation when an invitation is accepted`() = runTest {
        // Given
        val invitation = connectionInvitation()
        globalModalManager.showAcceptInvitationModal(invitation)
        whenever(acceptInvitationUseCase(any()))
            .thenReturn(AcceptInvitationUseCase.Result.Success(CONVERSATION_ID))
        advanceUntilIdle()

        // When
        globalModalManager.acceptInvitation()
        advanceUntilIdle()

        // Then - accepting exists to start talking to this person
        verify(navigationHandler).navigate(eq("chat/$CONVERSATION_ID"), any())
    }

    @Test
    fun `should leave the new-contact screen off the back stack when an invitation is accepted, so Back goes to where the flow began`() = runTest {
        // Given - the user came from the chat list into the new-contact screen, where the code is scanned or shown
        val invitation = connectionInvitation()
        globalModalManager.showAcceptInvitationModal(invitation)
        whenever(acceptInvitationUseCase(any()))
            .thenReturn(AcceptInvitationUseCase.Result.Success(CONVERSATION_ID))
        advanceUntilIdle()
        val stack = testNavController(RuntimeEnvironment.getApplication(), Destinations.HOME)
        stack.handleNavigationEvent(NavigationEvent.Navigate(Destinations.NEW_CONTACT))

        // When
        globalModalManager.acceptInvitation()
        advanceUntilIdle()
        val options = argumentCaptor<NavOptionsBuilder.() -> Unit>()
        verify(navigationHandler).navigate(eq("chat/$CONVERSATION_ID"), options.capture())
        stack.handleNavigationEvent(NavigationEvent.Navigate("chat/$CONVERSATION_ID", options.firstValue))

        // Then - the chat sits on the chat list, with no scanner between them
        assertEquals(listOf(Destinations.HOME, Destinations.CHAT_ROUTE_WITH_MESSAGE), stack.screenRoutes)
    }

    @Test
    fun `should open the chat on top when an invitation is accepted away from the new-contact screen`() = runTest {
        // Given - the invitation arrives while the user is on the chat list
        val invitation = connectionInvitation()
        globalModalManager.showAcceptInvitationModal(invitation)
        whenever(acceptInvitationUseCase(any()))
            .thenReturn(AcceptInvitationUseCase.Result.Success(CONVERSATION_ID))
        advanceUntilIdle()
        val stack = testNavController(RuntimeEnvironment.getApplication(), Destinations.HOME)

        // When
        globalModalManager.acceptInvitation()
        advanceUntilIdle()
        val options = argumentCaptor<NavOptionsBuilder.() -> Unit>()
        verify(navigationHandler).navigate(eq("chat/$CONVERSATION_ID"), options.capture())
        stack.handleNavigationEvent(NavigationEvent.Navigate("chat/$CONVERSATION_ID", options.firstValue))

        // Then - nothing else is taken off the stack
        assertEquals(listOf(Destinations.HOME, Destinations.CHAT_ROUTE_WITH_MESSAGE), stack.screenRoutes)
    }

    @Test
    fun `should confirm the connection when an invitation is accepted`() = runTest {
        // Given
        val confirmations = mutableListOf<Int>()
        val collector = launch { globalModalManager.transientMessages.toList(confirmations) }
        advanceUntilIdle()
        globalModalManager.showAcceptInvitationModal(connectionInvitation())
        whenever(acceptInvitationUseCase(any()))
            .thenReturn(AcceptInvitationUseCase.Result.Success(CONVERSATION_ID))
        advanceUntilIdle()

        // When
        globalModalManager.acceptInvitation()
        advanceUntilIdle()
        collector.cancel()

        // Then - a resource id, so the composable can resolve it in the user's locale
        assertEquals(listOf(R.string.invite_accepted_confirmation), confirmations)
    }

    @Test
    fun `should not prompt again for an invitation the user accepted`() = runTest {
        // Given - the mediator redelivers the same INVITE after it was accepted
        val invitation = connectionInvitation()
        globalModalManager.showAcceptInvitationModal(invitation)
        whenever(acceptInvitationUseCase(any()))
            .thenReturn(AcceptInvitationUseCase.Result.Success(CONVERSATION_ID))
        advanceUntilIdle()
        globalModalManager.acceptInvitation()
        advanceUntilIdle()

        // When
        globalModalManager.showAcceptInvitationModal(invitation)
        advanceUntilIdle()

        // Then
        assertFalse(globalModalManager.acceptInvitationModalState.first().isVisible)
    }

    @Test
    fun `should not prompt again for an invitation the user ignored`() = runTest {
        // Given
        val invitation = connectionInvitation()
        globalModalManager.showAcceptInvitationModal(invitation)
        advanceUntilIdle()
        globalModalManager.ignoreInvitation()
        advanceUntilIdle()

        // When - the same INVITE arrives again from the mediator
        globalModalManager.showAcceptInvitationModal(invitation)
        advanceUntilIdle()

        // Then - a dismissed invitation that pops straight back reads as the app ignoring the user
        assertFalse(globalModalManager.acceptInvitationModalState.first().isVisible)
    }

    @Test
    fun `should still prompt for a different invitation after one was ignored`() = runTest {
        // Given
        globalModalManager.showAcceptInvitationModal(connectionInvitation())
        advanceUntilIdle()
        globalModalManager.ignoreInvitation()
        advanceUntilIdle()

        // When
        globalModalManager.showAcceptInvitationModal(connectionInvitation(inviteId = "invite-456"))
        advanceUntilIdle()

        // Then - only that one invitation is silenced, not the sender and not the feature
        assertTrue(globalModalManager.acceptInvitationModalState.first().isVisible)
    }

    @Test
    fun `should announce a connection the other side just activated`() = runTest {
        // Given - the scanning side never sees a modal; without this the pairing completes silently
        val confirmations = mutableListOf<Int>()
        val collector = launch { globalModalManager.transientMessages.toList(confirmations) }
        advanceUntilIdle()

        // When
        globalModalManager.notifyConnectionActivated()
        advanceUntilIdle()
        collector.cancel()

        // Then
        assertEquals(listOf(R.string.invite_connection_active), confirmations)
    }

    @Test
    fun `failed acceptInvitation shows error and keeps modal open`() = runTest {
        // Given
        val invitation = ConnectionInvitation(
            inviteId = "invite-123",
            senderName = "Jacob Jones",
            senderDid = "did:example:jacob",
            receiverDid = "did:example:sara",
            timestamp = System.currentTimeMillis(),
        )
        globalModalManager.showAcceptInvitationModal(invitation)
        whenever(acceptInvitationUseCase(any()))
            .thenReturn(AcceptInvitationUseCase.Result.Error("Connection failed"))
        advanceUntilIdle()

        // When
        globalModalManager.acceptInvitation()
        advanceUntilIdle()

        // Then
        val state = globalModalManager.acceptInvitationModalState.first()
        assertTrue("Modal should remain visible after error", state.isVisible)
        // A generic failure shows the generic localized message, never the diagnostic text
        assertEquals(R.string.invite_error_accept_failed, state.error)
        assertFalse("Should not be loading after error", state.isLoading)
    }

    @Test
    fun `an accept with no connection says it needs one and keeps modal open`() = runTest {
        // Given
        val invitation = ConnectionInvitation(
            inviteId = "invite-123",
            senderName = "Jacob Jones",
            senderDid = "did:example:jacob",
            receiverDid = "did:example:sara",
            timestamp = System.currentTimeMillis(),
        )
        globalModalManager.showAcceptInvitationModal(invitation)
        whenever(acceptInvitationUseCase(any())).thenReturn(AcceptInvitationUseCase.Result.NeedsConnection)
        advanceUntilIdle()

        // When
        globalModalManager.acceptInvitation()
        advanceUntilIdle()

        // Then
        val state = globalModalManager.acceptInvitationModalState.first()
        assertTrue("Modal should remain visible", state.isVisible)
        assertEquals(R.string.error_needs_connection, state.error)
        assertFalse("Should not be loading", state.isLoading)
    }

    @Test
    fun `a QR code with no connection says it needs one, without a retry count`() = runTest {
        // Given
        whenever(generateInviteQrCodeWithRetryUseCase(any(), any())).thenReturn(GenerateInviteQrCodeWithRetryUseCase.Result.NeedsConnection)
        globalModalManager.showInviteModal("John Doe")

        // When
        globalModalManager.generateInviteQrCode()
        advanceUntilIdle()

        // Then
        val state = globalModalManager.inviteModalState.first()
        assertEquals(R.string.error_needs_connection, state.error)
        assertNull(state.errorAttempts)
        assertFalse(state.isLoading)
    }

    @Test
    fun `rejected acceptInvitation shows the localized reason`() = runTest {
        // Given
        val invitation = ConnectionInvitation(
            inviteId = "invite-123",
            senderName = "Jacob Jones",
            senderDid = "did:example:jacob",
            receiverDid = "did:example:sara",
            timestamp = System.currentTimeMillis(),
        )
        globalModalManager.showAcceptInvitationModal(invitation)
        whenever(acceptInvitationUseCase(any()))
            .thenReturn(AcceptInvitationUseCase.Result.Rejected(InvitationRejectionReason.EXPIRED))
        advanceUntilIdle()

        // When
        globalModalManager.acceptInvitation()
        advanceUntilIdle()

        // Then - a string resource, so the modal can render it in the user's locale
        val state = globalModalManager.acceptInvitationModalState.first()
        assertTrue("Modal should remain visible", state.isVisible)
        assertEquals(R.string.invite_error_expired, state.error)
    }

    @Test
    fun `unsolicited and mismatched invitations share one message`() = runTest {
        // Given
        val invitation = ConnectionInvitation(
            inviteId = "invite-123",
            senderName = "Jacob Jones",
            senderDid = "did:example:jacob",
            receiverDid = "did:example:sara",
            timestamp = System.currentTimeMillis(),
        )

        for (reason in listOf(InvitationRejectionReason.UNKNOWN_NONCE, InvitationRejectionReason.DID_MISMATCH)) {
            globalModalManager.showAcceptInvitationModal(invitation)
            whenever(acceptInvitationUseCase(any()))
                .thenReturn(AcceptInvitationUseCase.Result.Rejected(reason))
            advanceUntilIdle()

            // When
            globalModalManager.acceptInvitation()
            advanceUntilIdle()

            // Then - the two are deliberately indistinguishable to the user: telling them apart
            // would confirm which pairwise DIDs are live
            val state = globalModalManager.acceptInvitationModalState.first()
            assertEquals(R.string.invite_error_no_longer_valid, state.error)
        }
    }

    @Test
    fun `acceptInvitation shows loading state during operation`() = runTest {
        // Given
        val invitation = ConnectionInvitation(
            inviteId = "invite-123",
            senderName = "Jacob Jones",
            senderDid = "did:example:jacob",
            receiverDid = "did:example:sara",
            timestamp = System.currentTimeMillis(),
        )
        globalModalManager.showAcceptInvitationModal(invitation)
        whenever(acceptInvitationUseCase(any()))
            .thenReturn(AcceptInvitationUseCase.Result.Success("connection-456"))
        advanceUntilIdle()

        // When
        globalModalManager.acceptInvitation()

        // Then - before advancing time, should be loading
        val loadingState = globalModalManager.acceptInvitationModalState.first()
        assertTrue("Should be loading during operation", loadingState.isLoading)
        assertNull("No error during loading", loadingState.error)

        // After completion
        advanceUntilIdle()
        val finalState = globalModalManager.acceptInvitationModalState.first()
        assertFalse("Should not be visible after success", finalState.isVisible)
    }

    @Test
    fun `a second accept while the first is in flight is ignored`() = runTest {
        // Given an accept that has not come back yet
        globalModalManager.showAcceptInvitationModal(connectionInvitation())
        val acceptDone = CompletableDeferred<AcceptInvitationUseCase.Result>()
        whenever(acceptInvitationUseCase(any())).doSuspendableAnswer { acceptDone.await() }
        globalModalManager.acceptInvitation()
        advanceUntilIdle()

        // When the user taps accept again
        globalModalManager.acceptInvitation()
        advanceUntilIdle()

        // Then the invitation is accepted once
        verify(acceptInvitationUseCase, times(1)).invoke(any())
        assertTrue(globalModalManager.acceptInvitationModalState.first().isLoading)

        // And the first accept still completes normally
        acceptDone.complete(AcceptInvitationUseCase.Result.Success(CONVERSATION_ID))
        advanceUntilIdle()
        assertFalse(globalModalManager.acceptInvitationModalState.first().isVisible)
        verify(acceptInvitationUseCase, times(1)).invoke(any())
    }

    @Test
    fun `accept can be retried once a failed accept has come back`() = runTest {
        // Given an accept that failed
        globalModalManager.showAcceptInvitationModal(connectionInvitation())
        whenever(acceptInvitationUseCase(any())).thenReturn(AcceptInvitationUseCase.Result.Error("socket closed"))
        globalModalManager.acceptInvitation()
        advanceUntilIdle()

        // When the user tries again
        globalModalManager.acceptInvitation()
        advanceUntilIdle()

        // Then the retry is not swallowed by the in-flight guard
        verify(acceptInvitationUseCase, times(2)).invoke(any())
    }

    @Test
    fun `should keep the modal open and loading when it is dismissed during an accept`() = runTest {
        // Given an accept waiting on the mediator's confirmation
        val invitation = connectionInvitation()
        globalModalManager.showAcceptInvitationModal(invitation)
        val acceptDone = CompletableDeferred<AcceptInvitationUseCase.Result>()
        whenever(acceptInvitationUseCase(any())).doSuspendableAnswer { acceptDone.await() }
        globalModalManager.acceptInvitation()
        advanceUntilIdle()

        // When the user swipes the sheet away (Ignore, back and a tap outside all land here)
        globalModalManager.ignoreInvitation()
        advanceUntilIdle()

        // Then the accept keeps its modal, since it may already have reached the scanner
        val during = globalModalManager.acceptInvitationModalState.first()
        assertTrue(during.isVisible)
        assertTrue(during.isLoading)
        assertEquals(invitation, during.invitation)

        // and its result lands on that modal, where the user can retry
        acceptDone.complete(AcceptInvitationUseCase.Result.Error("INVITE-ACCEPT not confirmed by the mediator"))
        advanceUntilIdle()
        val after = globalModalManager.acceptInvitationModalState.first()
        assertTrue(after.isVisible)
        assertEquals(invitation, after.invitation)
        assertEquals(R.string.invite_error_accept_failed, after.error)

        // and once it has come back, the user can dismiss it
        globalModalManager.ignoreInvitation()
        advanceUntilIdle()
        assertFalse(globalModalManager.acceptInvitationModalState.first().isVisible)
    }

    @Test
    fun `should open the chat when a dismissed accept goes through, since the dismissal was refused`() = runTest {
        // Given an accept in flight and a dismissal that was refused
        globalModalManager.showAcceptInvitationModal(connectionInvitation())
        val acceptDone = CompletableDeferred<AcceptInvitationUseCase.Result>()
        whenever(acceptInvitationUseCase(any())).doSuspendableAnswer { acceptDone.await() }
        globalModalManager.acceptInvitation()
        advanceUntilIdle()
        globalModalManager.ignoreInvitation()
        advanceUntilIdle()

        // When the accept is confirmed
        acceptDone.complete(AcceptInvitationUseCase.Result.Success(CONVERSATION_ID))
        advanceUntilIdle()

        // Then the modal the user still saw closes into the chat
        assertFalse(globalModalManager.acceptInvitationModalState.first().isVisible)
        verify(navigationHandler).navigate(eq("chat/$CONVERSATION_ID"), any())
    }

    @Test
    fun `should release the modal when the accept ends on an Error the use case did not catch`() = runTest {
        // Given an accept that dies on an Error, which the use case's catch of Exception lets
        // through (Navia runs over JNA)
        val invitation = connectionInvitation()
        globalModalManager.showAcceptInvitationModal(invitation)
        whenever(acceptInvitationUseCase(any())).doSuspendableAnswer { throw UnsatisfiedLinkError("navia") }

        // When
        globalModalManager.acceptInvitation()
        advanceUntilIdle()

        // Then the modal stops loading and shows the generic error on its own invitation
        val state = globalModalManager.acceptInvitationModalState.first()
        assertTrue(state.isVisible)
        assertEquals(invitation, state.invitation)
        assertFalse("A modal left loading can never be dismissed", state.isLoading)
        assertEquals(R.string.invite_error_accept_failed, state.error)

        // and the user can retry, then dismiss it
        whenever(acceptInvitationUseCase(any())).thenReturn(AcceptInvitationUseCase.Result.Error("socket closed"))
        globalModalManager.acceptInvitation()
        advanceUntilIdle()
        verify(acceptInvitationUseCase, times(2)).invoke(any())
        globalModalManager.ignoreInvitation()
        advanceUntilIdle()
        assertFalse(globalModalManager.acceptInvitationModalState.first().isVisible)
    }

    @Test
    fun `should release the modal when the accept ends on a cancellation`() = runTest {
        // Given an accept that ends on a cancellation, which the use case rethrows (a timeout
        // that escaped the repository would look the same)
        val invitation = connectionInvitation()
        globalModalManager.showAcceptInvitationModal(invitation)
        whenever(acceptInvitationUseCase(any())).doSuspendableAnswer { throw CancellationException("accept abandoned") }

        // When
        globalModalManager.acceptInvitation()
        advanceUntilIdle()

        // Then the modal is not left loading, with Ignore disabled, for good
        val state = globalModalManager.acceptInvitationModalState.first()
        assertFalse(state.isLoading)
        assertEquals(R.string.invite_error_accept_failed, state.error)
        globalModalManager.ignoreInvitation()
        advanceUntilIdle()
        assertFalse(globalModalManager.acceptInvitationModalState.first().isVisible)
    }

    @Test
    fun `should hold a second invitation back until the accept in flight settles`() = runTest {
        // Given an accept of one invitation waiting on the mediator
        val first = connectionInvitation()
        val second = connectionInvitation(inviteId = "invite-456").copy(senderName = "Ana Ivic", senderDid = "did:example:ana")
        globalModalManager.showAcceptInvitationModal(first)
        val acceptDone = CompletableDeferred<AcceptInvitationUseCase.Result>()
        whenever(acceptInvitationUseCase(any())).doSuspendableAnswer { acceptDone.await() }
        globalModalManager.acceptInvitation()
        advanceUntilIdle()

        // When another person's INVITE arrives meanwhile
        globalModalManager.showAcceptInvitationModal(second)
        advanceUntilIdle()

        // Then the modal stays on the invitation being accepted
        assertEquals(first, globalModalManager.acceptInvitationModalState.first().invitation)

        // and once that accept goes through, the second one is offered rather than lost
        acceptDone.complete(AcceptInvitationUseCase.Result.Success(CONVERSATION_ID))
        advanceUntilIdle()
        val state = globalModalManager.acceptInvitationModalState.first()
        assertTrue(state.isVisible)
        assertEquals(second, state.invitation)
        assertFalse(state.isLoading)
        assertNull(state.error)
        assertEquals("AI", state.profileInitials)
        verify(navigationHandler).navigate(eq("chat/$CONVERSATION_ID"), any())
    }

    @Test
    fun `should show a failed accept on its own invitation when another one arrived meanwhile`() = runTest {
        // Given an accept in flight and a second invitation waiting behind it
        val first = connectionInvitation()
        val second = connectionInvitation(inviteId = "invite-456")
        globalModalManager.showAcceptInvitationModal(first)
        val acceptDone = CompletableDeferred<AcceptInvitationUseCase.Result>()
        whenever(acceptInvitationUseCase(any())).doSuspendableAnswer { acceptDone.await() }
        globalModalManager.acceptInvitation()
        advanceUntilIdle()
        globalModalManager.showAcceptInvitationModal(second)
        advanceUntilIdle()

        // When the first accept fails
        acceptDone.complete(AcceptInvitationUseCase.Result.Error("INVITE-ACCEPT not confirmed by the mediator"))
        advanceUntilIdle()

        // Then the error is shown on the invitation it belongs to, which can be retried
        val state = globalModalManager.acceptInvitationModalState.first()
        assertEquals(first, state.invitation)
        assertEquals(R.string.invite_error_accept_failed, state.error)

        // and the second one follows once the user is done with it
        globalModalManager.ignoreInvitation()
        advanceUntilIdle()
        assertEquals(second, globalModalManager.acceptInvitationModalState.first().invitation)
    }

    @Test
    fun `should drop a second scan of the same code once the first scan's accept went through`() = runTest {
        // Given the same QR code scanned twice: two INVITEs, one nonce, two sender DIDs
        val firstScan = connectionInvitation()
        val secondScan = firstScan.copy(senderDid = "did:example:jacob-second-scan")
        globalModalManager.showAcceptInvitationModal(firstScan)
        val acceptDone = CompletableDeferred<AcceptInvitationUseCase.Result>()
        whenever(acceptInvitationUseCase(any())).doSuspendableAnswer { acceptDone.await() }
        globalModalManager.acceptInvitation()
        advanceUntilIdle()
        globalModalManager.showAcceptInvitationModal(secondScan)
        advanceUntilIdle()

        // When the first scan's accept goes through
        acceptDone.complete(AcceptInvitationUseCase.Result.Success(CONVERSATION_ID))
        advanceUntilIdle()

        // Then the second scan is not offered: its nonce is burned, it could only fail
        assertFalse(globalModalManager.acceptInvitationModalState.first().isVisible)
    }

    @Test
    fun `should not queue an invitation that is already on screen`() = runTest {
        // Given
        val invitation = connectionInvitation()
        globalModalManager.showAcceptInvitationModal(invitation)
        advanceUntilIdle()

        // When the same INVITE is prompted again, then the modal closes
        globalModalManager.showAcceptInvitationModal(invitation)
        advanceUntilIdle()
        globalModalManager.hideAcceptInvitationModal()
        advanceUntilIdle()

        // Then it does not come straight back as its own follower
        assertFalse(globalModalManager.acceptInvitationModalState.first().isVisible)
    }

    @Test
    fun `ignoreInvitation hides modal`() = runTest {
        // Given
        val invitation = ConnectionInvitation(
            inviteId = "invite-123",
            senderName = "Jacob Jones",
            senderDid = "did:example:jacob",
            receiverDid = "did:example:sara",
            timestamp = System.currentTimeMillis(),
        )
        globalModalManager.showAcceptInvitationModal(invitation)
        advanceUntilIdle()

        // When
        globalModalManager.ignoreInvitation()
        advanceUntilIdle()

        // Then
        val state = globalModalManager.acceptInvitationModalState.first()
        assertFalse("Modal should be hidden after ignoring", state.isVisible)
    }

    @Test
    fun `a stored invitation is shown once the session is open`() = runTest {
        // Given - an invitation on the table, and the session open
        storedInvitations.value = listOf(connectionInvitation())

        // When
        advanceUntilIdle()

        // Then - the modal is up for it, with no handler having prompted
        val state = globalModalManager.acceptInvitationModalState.first()
        assertTrue(state.isVisible)
        assertEquals("invite-123", state.invitation?.inviteId)
    }

    @Test
    fun `a distributor waiting for consent shows only while the session is open, and the answer goes to the repository`() = runTest {
        val session = SessionFlows(authenticated = false)
        val locked = managerOver(session.manager)
        consentRequest.value = DistributorConsentRequest("io.example.push", "Example", GooglePush.AVAILABLE)
        advanceUntilIdle()
        assertNull(locked.distributorConsentRequest.value)

        session.authenticated.value = true
        advanceUntilIdle()
        assertEquals(DistributorConsentRequest("io.example.push", "Example", GooglePush.AVAILABLE), locked.distributorConsentRequest.value)

        locked.approveDistributor()
        locked.declineDistributor()
        advanceUntilIdle()
        verify(distributorConsent).approve("io.example.push")
        verify(distributorConsent).decline("io.example.push")
    }

    @Test
    fun `a stored invitation waits for the PIN and is not read before it`() = runTest {
        // Given - an invitation on the table, and a session that is not open yet
        storedInvitations.value = listOf(connectionInvitation())
        val session = SessionFlows(authenticated = false)
        val locked = managerOver(session.manager, recording = true, pendingInvites = pendingInvites)

        // When
        advanceUntilIdle()

        // Then - nothing shows, and the stored invitations were not read
        assertFalse(locked.acceptInvitationModalState.first().isVisible)
        assertEquals(emptyList<String>(), resolvedUseCases)

        // When - the PIN opens the session
        session.authenticated.value = true
        advanceUntilIdle()

        // Then - the invitation is shown
        assertTrue(locked.acceptInvitationModalState.first().isVisible)
    }

    @Test
    fun `ignoring a stored invitation removes it from the store`() = runTest {
        // Given - the stored invitation is on screen
        val invitation = connectionInvitation()
        storedInvitations.value = listOf(invitation)
        advanceUntilIdle()

        // When
        globalModalManager.ignoreInvitation()
        advanceUntilIdle()

        // Then - it is dismissed in the store, so a restart does not offer it again
        verify(dismissPendingInvitationUseCase).invoke(invitation)
        assertFalse(globalModalManager.acceptInvitationModalState.first().isVisible)
    }

    @Test
    fun `acceptInvitation with no invitation does nothing`() = runTest {
        // Given - no invitation shown
        val initialState = globalModalManager.acceptInvitationModalState.first()
        assertNull("No invitation initially", initialState.invitation)

        // When
        globalModalManager.acceptInvitation()
        advanceUntilIdle()

        // Then
        val finalState = globalModalManager.acceptInvitationModalState.first()
        assertEquals(initialState, finalState) // State should be unchanged
    }

    @Test
    fun `generateInitials works correctly for accept invitation modal`() = runTest {
        val testCases = mapOf(
            "Jacob Jones" to "JJ",
            "Alice" to "AL",
            "B" to "B",
            "John Middle Smith" to "JM", // Takes first two words
            "jane doe" to "JD", // Handles lowercase
            "  Spaced  Name  " to "SN", // Handles extra spaces
            "" to "",
            "   " to "",
        )

        testCases.forEach { (senderName, expectedInitials) ->
            // When
            val invitation = ConnectionInvitation(
                inviteId = "invite-test",
                senderName = senderName,
                senderDid = "did:example:test",
                receiverDid = "did:example:receiver",
                timestamp = System.currentTimeMillis(),
            )
            globalModalManager.showAcceptInvitationModal(invitation)
            advanceUntilIdle()

            // Then
            val state = globalModalManager.acceptInvitationModalState.first()
            assertEquals("Initials for '$senderName'", expectedInitials, state.profileInitials)

            // Reset for next test
            globalModalManager.hideAcceptInvitationModal()
            advanceUntilIdle()
        }
    }

    // Group creation

    @Test
    fun `should navigate to the member picker when a group is created`() = runTest {
        // Given
        whenever(createGroupUseCase("Weekend plans", null)).thenReturn(Result.success(groupConversation()))
        globalModalManager.showCreateGroupModal()
        globalModalManager.updateGroupName("Weekend plans")

        // When
        globalModalManager.createGroup()
        advanceUntilIdle()

        // Then - a fresh group has one member, so the picker comes before the chat
        verify(navigationHandler).navigate(eq("group_members/$GROUP_ID"), any())
        assertFalse(globalModalManager.createGroupModalState.first().isVisible)
    }

    @Test
    fun `should show a localized error and stay open when group creation fails`() = runTest {
        // Given
        whenever(createGroupUseCase(any(), anyOrNull(), any())).thenReturn(Result.failure(IllegalStateException("mediator down")))
        globalModalManager.showCreateGroupModal()
        globalModalManager.updateGroupName("Weekend plans")

        // When
        globalModalManager.createGroup()
        advanceUntilIdle()

        // Then
        val state = globalModalManager.createGroupModalState.first()
        assertTrue("Modal stays open so the user can retry", state.isVisible)
        assertFalse(state.isLoading)
        assertEquals(R.string.create_group_error_failed, state.error)
        verify(navigationHandler, never()).navigate(any(), any())
    }

    @Test
    fun `should say to use the main device when a group can only be made there`() = runTest {
        whenever(createGroupUseCase(any(), anyOrNull(), any())).thenReturn(Result.failure(GroupFailure.MainDeviceOnly()))
        globalModalManager.showCreateGroupModal()
        globalModalManager.updateGroupName("Weekend plans")

        globalModalManager.createGroup()
        advanceUntilIdle()

        assertEquals(R.string.maximum_from_main_device, globalModalManager.createGroupModalState.first().error)
    }

    @Test
    fun `should leave the next create-group modal alone when a cancelled create ends`() = runTest {
        val first = CompletableDeferred<Result<Conversation>>()
        whenever(createGroupUseCase(any(), anyOrNull(), any())).doSuspendableAnswer { first.await() }
        globalModalManager.showCreateGroupModal()
        globalModalManager.updateGroupName("Weekend plans")
        globalModalManager.createGroup()
        advanceUntilIdle()
        globalModalManager.hideCreateGroupModal()
        globalModalManager.showCreateGroupModal()
        globalModalManager.updateGroupName("Book club")

        first.complete(Result.success(groupConversation()))
        advanceUntilIdle()

        val state = globalModalManager.createGroupModalState.first()
        assertTrue(state.isVisible)
        assertEquals("Book club", state.groupName)
        verify(navigationHandler, never()).navigate(any(), any())
    }

    @Test
    fun `should say it needs a connection when group creation finds the socket down`() = runTest {
        // Given
        whenever(createGroupUseCase(any(), anyOrNull(), any())).thenReturn(Result.failure(GroupFailure.SocketNotConnected()))
        globalModalManager.showCreateGroupModal()
        globalModalManager.updateGroupName("Weekend plans")

        // When
        globalModalManager.createGroup()
        advanceUntilIdle()

        // Then
        val state = globalModalManager.createGroupModalState.first()
        assertTrue("Modal stays open so the user can retry", state.isVisible)
        assertFalse(state.isLoading)
        assertEquals(R.string.error_needs_connection, state.error)
        verify(navigationHandler, never()).navigate(any(), any())
    }

    @Test
    fun `should not leave the create-group modal loading when the use case throws outside its Result`() = runTest {
        // Given a create that fails with a throwable it did not fold into a Result
        whenever(createGroupUseCase(any(), anyOrNull(), any())).doSuspendableAnswer { throw IllegalStateException("Navia is closed") }
        globalModalManager.showCreateGroupModal()
        globalModalManager.updateGroupName("Weekend plans")

        // When
        globalModalManager.createGroup()
        advanceUntilIdle()

        // Then the modal lets go: not loading, with the error, open for a retry
        val state = globalModalManager.createGroupModalState.first()
        assertTrue(state.isVisible)
        assertFalse("The modal is stuck loading", state.isLoading)
        assertEquals(R.string.create_group_error_failed, state.error)
    }

    @Test
    fun `should not leave the create-group modal loading when the create is cancelled`() = runTest {
        // Given a create that is abandoned, as a cancelled scope abandons it
        whenever(createGroupUseCase(any(), anyOrNull(), any())).doSuspendableAnswer { throw CancellationException("create abandoned") }
        globalModalManager.showCreateGroupModal()
        globalModalManager.updateGroupName("Weekend plans")

        // When
        globalModalManager.createGroup()
        advanceUntilIdle()

        // Then
        assertFalse(globalModalManager.createGroupModalState.first().isLoading)
    }

    @Test
    fun `should create the group with the contacts a window's dialog chose`() = runTest {
        whenever(createGroupUseCase(any(), anyOrNull(), any())).thenReturn(Result.failure(GroupFailure.DoneOnMainDevice()))
        globalModalManager.showCreateGroupModal()
        globalModalManager.updateGroupName("Weekend plans")

        globalModalManager.createGroup(listOf("did:peer:ana"))
        advanceUntilIdle()

        verify(createGroupUseCase).invoke("Weekend plans", null, listOf("did:peer:ana"))
        assertFalse(globalModalManager.createGroupModalState.first().isVisible)
    }

    @Test
    fun `should log a failed group creation by the exception's type only, with no DID or throwable`() = runTest {
        // Given the create fails with an error that names a DID, as Navia's do
        whenever(createGroupUseCase(any(), anyOrNull(), any()))
            .thenReturn(Result.failure(IllegalStateException("cannot mint did:peer:2.Ez6LSourGroup")))
        globalModalManager.showCreateGroupModal()
        globalModalManager.updateGroupName("Weekend plans")
        ShadowLog.clear()

        // When
        globalModalManager.createGroup()
        advanceUntilIdle()

        // Then the event is logged with the type alone. Logger.w survives release builds, and a
        // debug build prints a throwable unsanitised, so none is attached.
        val warnings = ShadowLog.getLogsForTag("GlobalModalManager").filter { it.type == Log.WARN }
        assertTrue(warnings.map { it.msg }.contains("Group creation failed: IllegalStateException"))
        assertTrue("Expected no DID in $warnings", warnings.none { it.msg.contains("did:") })
        assertTrue("Expected no throwable on $warnings", warnings.all { it.throwable == null })
    }

    @Test
    fun `should create the group once when create is asked again while it runs`() = runTest {
        // Given a create that has not come back yet
        val created = CompletableDeferred<Result<Conversation>>()
        whenever(createGroupUseCase(any(), anyOrNull(), any())).doSuspendableAnswer { created.await() }
        globalModalManager.showCreateGroupModal()
        globalModalManager.updateGroupName("Weekend plans")
        globalModalManager.createGroup()
        advanceUntilIdle()

        // When the keyboard's Done asks for it again
        globalModalManager.createGroup()
        advanceUntilIdle()

        // Then one group is created, and the modal still waits for it
        verify(createGroupUseCase, times(1)).invoke(any(), anyOrNull(), any())
        assertTrue(globalModalManager.createGroupModalState.first().isLoading)

        // And its result is the one that opens the member picker
        created.complete(Result.success(groupConversation()))
        advanceUntilIdle()
        verify(navigationHandler, times(1)).navigate(eq("group_members/$GROUP_ID"), any())
    }

    @Test
    fun `should create again once a failed create has let the modal go`() = runTest {
        // Given a create that failed
        whenever(createGroupUseCase(any(), anyOrNull(), any())).thenReturn(Result.failure(IllegalStateException("mediator down")))
        globalModalManager.showCreateGroupModal()
        globalModalManager.updateGroupName("Weekend plans")
        globalModalManager.createGroup()
        advanceUntilIdle()

        // When the user retries
        globalModalManager.createGroup()
        advanceUntilIdle()

        // Then the retry runs
        verify(createGroupUseCase, times(2)).invoke(any(), anyOrNull(), any())
    }

    @Test
    fun `should reject a blank group name without calling the use case`() = runTest {
        // Given
        globalModalManager.showCreateGroupModal()

        // When
        globalModalManager.createGroup()
        advanceUntilIdle()

        // Then
        assertEquals(
            R.string.create_group_error_name_required,
            globalModalManager.createGroupModalState.first().error,
        )
        verify(createGroupUseCase, never())(any(), anyOrNull(), any())
    }

    // Incoming group invites

    @Test
    fun `should show the first pending invite once the user is authenticated`() = runTest {
        // Given
        val manager = createManager(pendingInvites = listOf(incomingInvite(), incomingInvite(id = "invite-2")))

        // When
        advanceUntilIdle()

        // Then
        val state = manager.groupInviteModalState.first()
        assertTrue("Pending invite should surface", state.isVisible)
        assertEquals(INVITE_ID, state.inviteId)
        assertEquals("Weekend plans", state.invite?.groupName)
    }

    @Test
    fun `should hold a pending invite back until setup is complete`() = runTest {
        // Given
        val manager = createManager(pendingInvites = listOf(incomingInvite()), isSetupCompleted = false)

        // When
        advanceUntilIdle()

        // Then - an invite must not interrupt onboarding
        assertFalse(manager.groupInviteModalState.first().isVisible)
    }

    @Test
    fun `should navigate to the group chat when an invite is accepted`() = runTest {
        // Given
        whenever(acceptGroupInviteUseCase(INVITE_ID)).thenReturn(Result.success(GROUP_ID))
        val manager = createManager(pendingInvites = listOf(incomingInvite()))
        advanceUntilIdle()

        // When
        manager.acceptGroupInvite()
        advanceUntilIdle()

        // Then
        verify(acceptGroupInviteUseCase)(INVITE_ID)
        verify(navigationHandler).navigate(eq("chat/$GROUP_ID"), any())
        assertFalse(manager.groupInviteModalState.first().isVisible)
    }

    @Test
    fun `should show a localized error and stay open when accepting an invite fails`() = runTest {
        // Given
        whenever(acceptGroupInviteUseCase(INVITE_ID))
            .thenReturn(Result.failure(IllegalStateException("mediator refused the DID")))
        val manager = createManager(pendingInvites = listOf(incomingInvite()))
        advanceUntilIdle()

        // When
        manager.acceptGroupInvite()
        advanceUntilIdle()

        // Then
        val state = manager.groupInviteModalState.first()
        assertTrue("Modal stays open so the user can retry", state.isVisible)
        assertFalse(state.isLoading)
        assertEquals(R.string.group_invite_error_accept_failed, state.error)
        verify(navigationHandler, never()).navigate(any(), any())
    }

    @Test
    fun `should say it needs a connection when accepting an invite finds the socket down`() = runTest {
        // Given
        whenever(acceptGroupInviteUseCase(INVITE_ID)).thenReturn(Result.failure(GroupFailure.SocketNotConnected()))
        val manager = createManager(pendingInvites = listOf(incomingInvite()))
        advanceUntilIdle()

        // When
        manager.acceptGroupInvite()
        advanceUntilIdle()

        // Then
        val state = manager.groupInviteModalState.first()
        assertTrue("Modal stays open so the user can retry", state.isVisible)
        assertFalse(state.isLoading)
        assertEquals(R.string.error_needs_connection, state.error)
    }

    @Test
    fun `should not leave the group invite modal loading when the accept throws outside its Result`() = runTest {
        // Given
        whenever(acceptGroupInviteUseCase(INVITE_ID)).doSuspendableAnswer { throw IllegalStateException("database is locked") }
        val manager = createManager(pendingInvites = listOf(incomingInvite()))
        advanceUntilIdle()

        // When
        manager.acceptGroupInvite()
        advanceUntilIdle()

        // Then the modal stops loading and says the accept failed, so the user can retry or ignore
        val state = manager.groupInviteModalState.first()
        assertTrue(state.isVisible)
        assertFalse("The modal is stuck loading", state.isLoading)
        assertEquals(R.string.group_invite_error_accept_failed, state.error)
    }

    // QR scan invite

    @Test
    fun `should keep the QR scan invite modal loading until the invite was sent, then close it`() = runTest {
        // Given the modal for a scanned contact, and an invite that is still being sent
        val sent = CompletableDeferred<Unit>()
        var named: String? = null
        globalModalManager.showQrScanInviteModal("Bojana") { name ->
            named = name
            sent.await()
        }

        // When the user taps Invite
        globalModalManager.generateInviteQrCode()
        advanceUntilIdle()

        // Then the callback has the name and the modal is up, loading, so the camera does not come back mid-send
        assertEquals("Bojana", named)
        val loading = globalModalManager.inviteModalState.first()
        assertTrue(loading.isVisible)
        assertTrue(loading.isLoading)

        // When the invite is done
        sent.complete(Unit)
        advanceUntilIdle()

        // Then the modal closes
        assertFalse(globalModalManager.inviteModalState.first().isVisible)
    }

    @Test
    fun `should close the QR scan invite modal when the send throws`() = runTest {
        // Given
        globalModalManager.showQrScanInviteModal("Bojana") { throw IllegalStateException("socket closed") }

        // When
        globalModalManager.generateInviteQrCode()
        advanceUntilIdle()

        // Then the modal is never stuck loading
        val state = globalModalManager.inviteModalState.first()
        assertFalse(state.isVisible)
        assertFalse(state.isLoading)
    }

    @Test
    fun `should send the QR scan invite once when Invite is tapped again while it runs`() = runTest {
        // Given
        val sent = CompletableDeferred<Unit>()
        var calls = 0
        globalModalManager.showQrScanInviteModal("Bojana") {
            calls++
            sent.await()
        }
        globalModalManager.generateInviteQrCode()
        advanceUntilIdle()

        // When the keyboard's Done asks again
        globalModalManager.generateInviteQrCode()
        advanceUntilIdle()

        // Then
        assertEquals(1, calls)
        sent.complete(Unit)
    }

    @Test
    fun `should reject the invite and close the modal when it is ignored`() = runTest {
        // Given
        whenever(rejectGroupInviteUseCase(INVITE_ID)).thenReturn(Result.success(Unit))
        val manager = createManager(pendingInvites = listOf(incomingInvite()))
        advanceUntilIdle()

        // When
        manager.rejectGroupInvite()
        advanceUntilIdle()

        // Then
        verify(rejectGroupInviteUseCase)(INVITE_ID)
        val state = manager.groupInviteModalState.first()
        assertFalse(state.isVisible)
        assertNull(state.invite)
        verify(navigationHandler, never()).navigate(any(), any())
    }

    @Test
    fun `should not reopen an invite the user has already ignored`() = runTest {
        // Given - the stream keeps replaying the invite until the rejection reaches the database
        whenever(rejectGroupInviteUseCase(INVITE_ID)).thenReturn(Result.success(Unit))
        val invites = MutableStateFlow(listOf(incomingInvite()))
        whenever(getPendingGroupInvitesUseCase()).thenReturn(invites)
        whenever(authenticationStateManager.isAuthenticated).thenReturn(MutableStateFlow(true))
        whenever(authenticationStateManager.isSetupCompleted).thenReturn(MutableStateFlow(true))
        val manager = managerOver(authenticationStateManager)
        advanceUntilIdle()

        // When
        manager.rejectGroupInvite()
        advanceUntilIdle()
        invites.value = listOf(incomingInvite())
        advanceUntilIdle()

        // Then
        assertFalse(manager.groupInviteModalState.first().isVisible)
    }

    @Test
    fun `should close the sheet of an invite settled elsewhere while another one waits`() = runTest {
        val invites = MutableStateFlow(listOf(incomingInvite(), incomingInvite(id = "invite-2")))
        whenever(getPendingGroupInvitesUseCase()).thenReturn(invites)
        whenever(authenticationStateManager.isAuthenticated).thenReturn(MutableStateFlow(true))
        whenever(authenticationStateManager.isSetupCompleted).thenReturn(MutableStateFlow(true))
        val manager = managerOver(authenticationStateManager)
        advanceUntilIdle()

        invites.value = listOf(incomingInvite(id = "invite-2"))
        advanceUntilIdle()

        assertEquals("invite-2", manager.groupInviteModalState.first().inviteId)
    }

    @Test
    fun `should show an ignored invite again when its inviter sends it again`() = runTest {
        // Given the user ignored the invite and its row left the pending stream
        whenever(rejectGroupInviteUseCase(INVITE_ID)).thenReturn(Result.success(Unit))
        val invites = MutableStateFlow(listOf(incomingInvite()))
        whenever(getPendingGroupInvitesUseCase()).thenReturn(invites)
        whenever(authenticationStateManager.isAuthenticated).thenReturn(MutableStateFlow(true))
        whenever(authenticationStateManager.isSetupCompleted).thenReturn(MutableStateFlow(true))
        val manager = managerOver(authenticationStateManager)
        advanceUntilIdle()
        manager.rejectGroupInvite()
        invites.value = emptyList()
        advanceUntilIdle()

        // When the resend takes the same row back, arrived anew
        invites.value = listOf(incomingInvite(receivedAt = 90_000L))
        advanceUntilIdle()

        // Then the modal shows it
        val state = manager.groupInviteModalState.first()
        assertTrue(state.isVisible)
        assertEquals(INVITE_ID, state.inviteId)
    }

    @Test
    fun `should close the invite for this run without declining it when it is dismissed`() = runTest {
        val invites = MutableStateFlow(listOf(incomingInvite()))
        whenever(getPendingGroupInvitesUseCase()).thenReturn(invites)
        whenever(authenticationStateManager.isAuthenticated).thenReturn(MutableStateFlow(true))
        whenever(authenticationStateManager.isSetupCompleted).thenReturn(MutableStateFlow(true))
        val manager = managerOver(authenticationStateManager)
        advanceUntilIdle()

        manager.dismissGroupInvite()
        advanceUntilIdle()
        invites.value = listOf(incomingInvite())
        advanceUntilIdle()

        assertFalse(manager.groupInviteModalState.first().isVisible)
        verify(rejectGroupInviteUseCase, never()).invoke(any())
    }

    // Group fixtures

    private fun groupConversation() = Conversation(
        id = GROUP_ID,
        name = "Weekend plans",
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = ConversationType.GROUP,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )

    // before the PIN

    /**
     * The pending-invite query of the managers these tests build. Not the shared one: the manager
     * [setup] builds is authenticated, and its collector would query the shared one too.
     */
    private val pendingInvites: GetPendingGroupInvitesUseCase = org.mockito.kotlin.mock()

    @Test
    fun `should resolve no use case and query no pending invite before the session is open`() = runTest {
        // Given - the login screen of a returning user, where MainNavigation builds the manager
        val session = SessionFlows(authenticated = false)

        // When
        managerOver(session.manager, recording = true, pendingInvites = pendingInvites)
        advanceUntilIdle()

        // Then - nothing that reaches the database was built or asked
        assertEquals(emptyList<String>(), resolvedUseCases)
        verify(pendingInvites, never()).invoke()
    }

    @Test
    fun `should query pending invites only while the session is open`() = runTest {
        // Given - a stream that records each query and its end
        val session = SessionFlows(authenticated = false)
        val events = mutableListOf<String>()
        whenever(pendingInvites()).thenReturn(
            flow<List<IncomingGroupInvite>> {
                events += "query"
                awaitCancellation()
            }.onCompletion { events += "end" },
        )
        managerOver(session.manager, pendingInvites = pendingInvites)
        advanceUntilIdle()
        assertEquals(emptyList<String>(), events)

        // When - the PIN opens the session
        session.authenticated.value = true
        advanceUntilIdle()

        // Then
        assertEquals(listOf("query"), events)

        // When - the lock closes it
        session.authenticated.value = false
        advanceUntilIdle()

        // Then - the query ends with the session
        assertEquals(listOf("query", "end"), events)
    }

    @Test
    fun `should show a pending invite once the PIN opens the session`() = runTest {
        // Given
        val session = SessionFlows(authenticated = false)
        whenever(pendingInvites()).thenReturn(flowOf(listOf(incomingInvite())))
        val manager = managerOver(session.manager, pendingInvites = pendingInvites)
        advanceUntilIdle()
        assertFalse(manager.groupInviteModalState.first().isVisible)

        // When
        session.authenticated.value = true
        advanceUntilIdle()

        // Then
        val state = manager.groupInviteModalState.first()
        assertTrue(state.isVisible)
        assertEquals(INVITE_ID, state.inviteId)
    }

    @Test
    fun `should query again in the next session after a query failed`() = runTest {
        // Given - the first session's query fails
        val session = SessionFlows(authenticated = true)
        var queries = 0
        whenever(pendingInvites()).thenAnswer {
            queries++
            if (queries == 1) flow<List<IncomingGroupInvite>> { throw IllegalStateException("database closed") } else flowOf(listOf(incomingInvite()))
        }
        val manager = managerOver(session.manager, pendingInvites = pendingInvites)
        advanceUntilIdle()
        assertFalse(manager.groupInviteModalState.first().isVisible)

        // When - the session closes and the next PIN opens another
        session.authenticated.value = false
        advanceUntilIdle()
        session.authenticated.value = true
        advanceUntilIdle()

        // Then - the failure ended that query only
        assertEquals(2, queries)
        assertTrue(manager.groupInviteModalState.first().isVisible)
    }

    /** The names of the use cases a recording manager resolved. */
    private val resolvedUseCases = mutableListOf<String>()

    /** An [AuthenticationStateManager] whose two flows a test sets, setup completed by default. */
    private class SessionFlows(authenticated: Boolean, setupCompleted: Boolean = true) {
        val authenticated = MutableStateFlow(authenticated)
        val setupCompleted = MutableStateFlow(setupCompleted)
        val manager: AuthenticationStateManager = org.mockito.kotlin.mock {
            on { isAuthenticated } doReturn this@SessionFlows.authenticated
            on { isSetupCompleted } doReturn this@SessionFlows.setupCompleted
            on { isLocked } doReturn MutableStateFlow(false)
        }
    }

    /**
     * A manager over [authStateManager] with the mocked use cases, [pendingInvites] as its
     * pending-invite query, each handed out through a Lazy that records its resolution in
     * [resolvedUseCases] when [recording] is set.
     */
    private fun managerOver(
        authStateManager: AuthenticationStateManager,
        recording: Boolean = false,
        pendingInvites: GetPendingGroupInvitesUseCase = getPendingGroupInvitesUseCase,
    ): GlobalModalManager {
        fun <T : Any> lazyOf(name: String, value: T) = dagger.Lazy {
            if (recording) resolvedUseCases += name
            value
        }
        return GlobalModalManager(
            acceptInvitationUseCase = lazyOf("acceptInvitation", acceptInvitationUseCase),
            generateInviteQrCodeWithRetryUseCase = lazyOf("generateInviteQrCode", generateInviteQrCodeWithRetryUseCase),
            createGroupUseCase = lazyOf("createGroup", createGroupUseCase),
            acceptGroupInviteUseCase = lazyOf("acceptGroupInvite", acceptGroupInviteUseCase),
            rejectGroupInviteUseCase = lazyOf("rejectGroupInvite", rejectGroupInviteUseCase),
            getPendingGroupInvitesUseCase = lazyOf("getPendingGroupInvites", pendingInvites),
            observePendingInvitationsUseCase = lazyOf("observePendingInvitations", observePendingInvitationsUseCase),
            dismissPendingInvitationUseCase = lazyOf("dismissPendingInvitation", dismissPendingInvitationUseCase),
            observeDistributorConsentUseCase = dagger.Lazy { ObserveDistributorConsentUseCase(distributorConsent) },
            approveDistributorUseCase = dagger.Lazy { ApproveDistributorUseCase(distributorConsent) },
            declineDistributorUseCase = dagger.Lazy { DeclineDistributorUseCase(distributorConsent) },
            authenticationStateManager = authStateManager,
            navigationHandler = navigationHandler,
            bitmapDispatcher = testDispatcher,
        )
    }

    private fun incomingInvite(id: String = INVITE_ID, receivedAt: Long = 0L) = IncomingGroupInvite(
        groupId = GROUP_ID,
        inviterGroupDid = "did:peer:inviter-group",
        inviterPairwiseDid = "did:peer:inviter-pairwise",
        inviterName = "Alice",
        nonce = "nonce",
        receivedAt = receivedAt,
        id = id,
        groupName = "Weekend plans",
    )
}
