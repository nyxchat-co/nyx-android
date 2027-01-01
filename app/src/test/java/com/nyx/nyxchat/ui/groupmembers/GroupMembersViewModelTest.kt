package com.nyx.nyxchat.ui.groupmembers

import android.util.Log
import androidx.lifecycle.SavedStateHandle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.chats.usecase.GetConversationsUseCase
import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.group.usecase.GetGroupInviteStandingUseCase
import com.nyx.nyxchat.domain.group.usecase.GetGroupMembersUseCase
import com.nyx.nyxchat.domain.group.usecase.SendGroupInviteUseCase
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupInvite
import com.nyx.nyxchat.domain.model.GroupInviteStanding
import com.nyx.nyxchat.domain.model.GroupInviteStatus
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.websocket.usecase.RequireConnectionUseCase
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeTone
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.util.LogCapture
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import kotlin.random.Random

/**
 * Tests for the group member picker: who shows up as a candidate, how selection and search
 * behave, and what happens when part of the invite fan-out fails.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupMembersViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val getConversationsUseCase: GetConversationsUseCase = mock()
    private val getGroupInviteStandingUseCase: GetGroupInviteStandingUseCase = mock()
    private val sendGroupInviteUseCase: SendGroupInviteUseCase = mock()
    private val getGroupMembersUseCase: GetGroupMembersUseCase = mock()
    private val navigationHandler: NavigationHandler = mock()
    private val notifier: InAppNotifier = mock()

    private companion object {
        const val GROUP_ID = "group-1"
        const val ALICE_DID = "did:peer:alice"
        const val BOB_DID = "did:peer:bob"
        const val CAROL_DID = "did:peer:carol"
    }

    private fun viewModel(
        spacing: ChatSpacing = ChatSpacing({ false }, Random(1)),
        saved: SavedStateHandle = SavedStateHandle(mapOf(GroupMembersViewModel.ARG_GROUP_ID to GROUP_ID)),
    ) = GroupMembersViewModel(
        getConversationsUseCase = getConversationsUseCase,
        getGroupInviteStandingUseCase = getGroupInviteStandingUseCase,
        sendGroupInviteUseCase = sendGroupInviteUseCase,
        getGroupMembersUseCase = getGroupMembersUseCase,
        navigationHandler = navigationHandler,
        notifier = notifier,
        savedStateHandle = saved,
        spacing = spacing,
        appScope = CoroutineScope(mainDispatcherRule.testDispatcher),
    )

    @Before
    fun setUp() = runTest {
        // Most tests start from a group nobody has been invited to yet, created on this device.
        whenever(getGroupInviteStandingUseCase(GROUP_ID)).thenReturn(GroupInviteStanding())
    }

    @Test
    fun `should list only active direct conversations as candidates`() = runTest {
        // Given
        whenever(getConversationsUseCase()).thenReturn(
            flowOf(
                listOf(
                    directConversation("c1", ALICE_DID, "Alice"),
                    directConversation("c2", BOB_DID, "Bob"),
                    directConversation("c3", "did:peer:pending", "Pending", status = ConversationStatus.PENDING),
                    groupConversation("c4", "Some group"),
                ),
            ),
        )

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertEquals(listOf(ALICE_DID, BOB_DID), state.candidates.map { it.pairwiseDid })
        assertFalse(state.isLoading)
        assertFalse(state.showEmptyState)
    }

    @Test
    fun `a contact is listed by nickname and picture, and invited under the name they chose`() = runTest {
        val conversation = directConversation("c1", ALICE_DID, "Alice").copy(nickname = "Mum", hasAvatar = true, avatarRev = 3)
        whenever(getConversationsUseCase()).thenReturn(flowOf(listOf(conversation)))
        whenever(sendGroupInviteUseCase(any(), any(), any())).thenReturn(Result.success(groupInvite(ALICE_DID)))

        val vm = viewModel()
        advanceUntilIdle()
        val candidate = vm.uiState.value.candidates.single()
        assertEquals("Mum" to AvatarRef("c1", 3), candidate.displayName to candidate.avatar)

        vm.onCandidateToggled(ALICE_DID)
        vm.onInviteClicked()
        advanceUntilIdle()
        verify(sendGroupInviteUseCase).invoke(GROUP_ID, ALICE_DID, "Alice")
    }

    @Test
    fun `should show the empty state when there are no direct conversations`() = runTest {
        // Given
        whenever(getConversationsUseCase()).thenReturn(flowOf(emptyList()))

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then
        assertTrue(vm.uiState.first().showEmptyState)
    }

    @Test
    fun `should add and remove a candidate when it is toggled twice`() = runTest {
        // Given
        whenever(getConversationsUseCase()).thenReturn(
            flowOf(listOf(directConversation("c1", ALICE_DID, "Alice"))),
        )
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onCandidateToggled(ALICE_DID)

        // Then
        assertEquals(setOf(ALICE_DID), vm.uiState.first().selectedDids)
        assertEquals(1, vm.uiState.first().selectedCount)

        // When
        vm.onCandidateToggled(ALICE_DID)

        // Then
        assertTrue(vm.uiState.first().selectedDids.isEmpty())
        assertFalse(vm.uiState.first().hasSelection)
    }

    @Test
    fun `should narrow the visible candidates when a search query is typed`() = runTest {
        // Given
        whenever(getConversationsUseCase()).thenReturn(
            flowOf(
                listOf(
                    directConversation("c1", ALICE_DID, "Alice Anderson"),
                    directConversation("c2", BOB_DID, "Bob Brown"),
                ),
            ),
        )
        val vm = viewModel()
        advanceUntilIdle()

        // When — case-insensitive substring match
        vm.onSearchQueryChanged("ander")

        // Then
        val state = vm.uiState.first()
        assertEquals(listOf("Alice Anderson"), state.visibleCandidates.map { it.displayName })
        assertFalse(state.showNoMatches)

        // When — a query nothing matches
        vm.onSearchQueryChanged("zzz")

        // Then
        assertTrue(vm.uiState.first().showNoMatches)
    }

    @Test
    fun `should invite every selected member and open the group chat when all invites succeed`() = runTest {
        // Given
        whenever(getConversationsUseCase()).thenReturn(
            flowOf(
                listOf(
                    directConversation("c1", ALICE_DID, "Alice"),
                    directConversation("c2", BOB_DID, "Bob"),
                ),
            ),
        )
        whenever(sendGroupInviteUseCase(eq(GROUP_ID), any(), any()))
            .thenReturn(Result.success(groupInvite(ALICE_DID)))

        val vm = viewModel()
        advanceUntilIdle()
        vm.onCandidateToggled(ALICE_DID)
        vm.onCandidateToggled(BOB_DID)

        // When
        vm.onInviteClicked()
        advanceUntilIdle()

        // Then — one invite per selected person, then straight to the group chat
        verify(sendGroupInviteUseCase)(eq(GROUP_ID), eq(ALICE_DID), eq("Alice"))
        verify(sendGroupInviteUseCase)(eq(GROUP_ID), eq(BOB_DID), eq("Bob"))
        verify(navigationHandler).navigate(eq("chat/$GROUP_ID"), any())

        val state = vm.uiState.first()
        assertFalse(state.isInviting)
        assertTrue(state.selectedDids.isEmpty())
        assertTrue(state.failedDids.isEmpty())
    }

    @Test
    fun `should still invite the others and stay on the picker when one invite fails`() = runTest {
        // Given
        whenever(getConversationsUseCase()).thenReturn(
            flowOf(
                listOf(
                    directConversation("c1", ALICE_DID, "Alice"),
                    directConversation("c2", BOB_DID, "Bob"),
                ),
            ),
        )
        whenever(sendGroupInviteUseCase(eq(GROUP_ID), eq(ALICE_DID), any()))
            .thenReturn(Result.success(groupInvite(ALICE_DID)))
        whenever(sendGroupInviteUseCase(eq(GROUP_ID), eq(BOB_DID), any()))
            .thenReturn(Result.failure(IllegalStateException("no route to peer")))

        val vm = viewModel()
        advanceUntilIdle()
        vm.onCandidateToggled(ALICE_DID)
        vm.onCandidateToggled(BOB_DID)

        // When
        vm.onInviteClicked()
        advanceUntilIdle()

        // Then — Bob's failure did not abort Alice's invite
        verify(sendGroupInviteUseCase)(eq(GROUP_ID), eq(ALICE_DID), eq("Alice"))
        verify(sendGroupInviteUseCase)(eq(GROUP_ID), eq(BOB_DID), eq("Bob"))

        val state = vm.uiState.first()
        assertEquals(setOf(BOB_DID), state.failedDids)
        assertEquals(listOf("Bob"), state.failedNames)
        // Only the failure stays selected, so pressing Invite again retries exactly that one
        assertEquals(setOf(BOB_DID), state.selectedDids)
        assertFalse(state.allInvitesFailed)
        assertFalse(state.isInviting)

        // And the user is kept on the picker so the failure is readable
        verify(navigationHandler, never()).navigate(any(), any())
    }

    @Test
    fun `should do nothing visible when an invite is sent again within the minute`() = runTest {
        // Given Bob already has an invite and the resend is refused as too soon
        whenever(getGroupInviteStandingUseCase(GROUP_ID)).thenReturn(GroupInviteStanding(invitedPairwiseDids = setOf(BOB_DID)))
        whenever(getConversationsUseCase()).thenReturn(flowOf(listOf(directConversation("c2", BOB_DID, "Bob"))))
        whenever(sendGroupInviteUseCase(eq(GROUP_ID), eq(BOB_DID), any())).thenReturn(Result.failure(GroupFailure.ResendTooSoon()))
        val vm = viewModel()
        advanceUntilIdle()
        vm.onCandidateToggled(BOB_DID)

        // When
        vm.onInviteClicked()
        advanceUntilIdle()

        // Then no failure mark, no banner, and the picker stays where it is
        val state = vm.uiState.first()
        assertTrue(state.failedDids.isEmpty())
        assertTrue(state.selectedDids.isEmpty())
        assertFalse(state.allInvitesFailed)
        assertFalse(state.isInviting)
        verify(navigationHandler, never()).navigate(any(), any())
    }

    @Test
    fun `should stop the fan-out and say it needs a connection when the first invite finds the socket down`() = runTest {
        // Given three contacts selected and no connection
        whenever(getConversationsUseCase()).thenReturn(
            flowOf(
                listOf(
                    directConversation("c1", ALICE_DID, "Alice"),
                    directConversation("c2", BOB_DID, "Bob"),
                    directConversation("c3", CAROL_DID, "Carol"),
                ),
            ),
        )
        whenever(sendGroupInviteUseCase(eq(GROUP_ID), any(), any()))
            .thenReturn(Result.failure(GroupFailure.SocketNotConnected()))

        val vm = viewModel()
        advanceUntilIdle()
        vm.onCandidateToggled(ALICE_DID)
        vm.onCandidateToggled(BOB_DID)
        vm.onCandidateToggled(CAROL_DID)

        // When
        vm.onInviteClicked()
        advanceUntilIdle()

        // Then the others are not tried, every one of them is marked failed, and the banner says why
        verify(sendGroupInviteUseCase, times(1))(any(), any(), any())
        val state = vm.uiState.first()
        assertEquals(setOf(ALICE_DID, BOB_DID, CAROL_DID), state.failedDids)
        assertTrue(state.allInvitesFailed)
        assertEquals(RequireConnectionUseCase.needsConnection(), vm.error.value)
        verify(navigationHandler, never()).navigate(any(), any())
    }

    @Test
    fun `an invite the main device sent counts as sent and is said to have gone from there`() = runTest {
        whenever(getConversationsUseCase()).thenReturn(flowOf(listOf(directConversation("c1", ALICE_DID, "Alice"))))
        whenever(sendGroupInviteUseCase(eq(GROUP_ID), any(), any())).thenReturn(Result.failure(GroupFailure.DoneOnMainDevice()))
        val vm = viewModel()
        advanceUntilIdle()
        vm.onCandidateToggled(ALICE_DID)

        vm.onInviteClicked()
        advanceUntilIdle()

        verify(notifier).show(R.string.group_invite_sent_by_main_device, NoticeTone.Success)
        assertTrue(vm.uiState.first().failedDids.isEmpty())
        verify(navigationHandler).navigate(eq("chat/$GROUP_ID"), any())
    }

    @Test
    fun `an invite only the main device could have sent stops the fan-out, and the banner says why`() {
        listOf(
            GroupFailure.MainDeviceAway() to R.string.word_code_error_main_device,
            GroupFailure.MainDeviceOutdated() to R.string.main_device_outdated,
            GroupFailure.InviteOnMainDevice() to R.string.group_invite_from_main_device,
            GroupFailure.DeviceClocksDiffer() to R.string.device_clocks_differ,
        ).forEach { (failure, text) ->
            runTest {
                whenever(getConversationsUseCase()).thenReturn(flowOf(listOf(directConversation("c1", ALICE_DID, "Alice"), directConversation("c2", BOB_DID, "Bob"))))
                whenever(sendGroupInviteUseCase(eq(GROUP_ID), any(), any())).thenReturn(Result.failure(failure))
                val vm = viewModel()
                advanceUntilIdle()
                vm.onCandidateToggled(ALICE_DID)
                vm.onCandidateToggled(BOB_DID)

                vm.onInviteClicked()
                advanceUntilIdle()

                verify(sendGroupInviteUseCase, never())(any(), eq(BOB_DID), any())
                assertEquals(setOf(ALICE_DID, BOB_DID), vm.uiState.first().failedDids)
                assertEquals(text, (vm.error.value as AppError.ActionFailed).messageResId)
                // The window's panel covers the banner and says it itself
                assertEquals(text, vm.uiState.first().stoppedBecause)
                vm.onCandidateToggled(BOB_DID)
                assertNull(vm.uiState.first().stoppedBecause)
            }
        }
    }

    @Test
    fun `should flag a total failure when no invite gets through`() = runTest {
        // Given
        whenever(getConversationsUseCase()).thenReturn(
            flowOf(listOf(directConversation("c1", ALICE_DID, "Alice"))),
        )
        whenever(sendGroupInviteUseCase(eq(GROUP_ID), any(), any()))
            .thenReturn(Result.failure(IllegalStateException("offline")))

        val vm = viewModel()
        advanceUntilIdle()
        vm.onCandidateToggled(ALICE_DID)

        // When
        vm.onInviteClicked()
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertTrue(state.allInvitesFailed)
        assertEquals(setOf(ALICE_DID), state.failedDids)
        verify(navigationHandler, never()).navigate(any(), any())
    }

    @Test
    fun `no log line of a failed invite carries a DID, Navia's text or a throwable`() = runTest {
        // Given an invite refused with Navia text naming the member
        whenever(getConversationsUseCase()).thenReturn(
            flowOf(listOf(directConversation("c1", ALICE_DID, "Alice"))),
        )
        whenever(sendGroupInviteUseCase(eq(GROUP_ID), any(), any()))
            .thenReturn(Result.failure(IllegalStateException("Packing error: unknown recipient $ALICE_DID")))
        val vm = viewModel()
        advanceUntilIdle()
        vm.onCandidateToggled(ALICE_DID)

        LogCapture().use { log ->
            // When
            vm.onInviteClicked()
            advanceUntilIdle()

            // Then the failure is logged by type only. A debug build prints a throwable
            // unsanitised, so none is attached.
            val warnings = log.lines("GroupMembersViewModel", Log.WARN)
            val lines = warnings.map { it.msg }
            assertEquals(listOf("Group invite failed for one member: IllegalStateException"), lines)
            assertTrue("Expected no throwable on $warnings", warnings.all { it.throwable == null })
        }
    }

    @Test
    fun `a refused invite is logged by the refusal's type`() = runTest {
        // Given the repository refuses the invite: the creator removed this member
        whenever(getConversationsUseCase()).thenReturn(
            flowOf(listOf(directConversation("c1", ALICE_DID, "Alice"))),
        )
        whenever(sendGroupInviteUseCase(eq(GROUP_ID), any(), any()))
            .thenReturn(Result.failure(GroupFailure.RejoinRefused()))
        val vm = viewModel()
        advanceUntilIdle()
        vm.onCandidateToggled(ALICE_DID)

        LogCapture().use { log ->
            // When
            vm.onInviteClicked()
            advanceUntilIdle()

            // Then the type says what happened
            val lines = log.lines("GroupMembersViewModel", Log.WARN).map { it.msg }
            assertEquals(listOf("Group invite failed for one member: RejoinRefused"), lines)
        }
    }

    @Test
    fun `a cancelled invite is not counted as a failure and stops the fan-out`() = runTest {
        // Given two members, and the first invite is cancelled
        whenever(getConversationsUseCase()).thenReturn(
            flowOf(
                listOf(
                    directConversation("c1", ALICE_DID, "Alice"),
                    directConversation("c2", BOB_DID, "Bob"),
                ),
            ),
        )
        whenever(sendGroupInviteUseCase(eq(GROUP_ID), eq(ALICE_DID), any())).thenAnswer { throw CancellationException("cancelled") }
        whenever(sendGroupInviteUseCase(eq(GROUP_ID), eq(BOB_DID), any())).thenReturn(Result.success(groupInvite(BOB_DID)))
        val vm = viewModel()
        advanceUntilIdle()
        vm.onCandidateToggled(ALICE_DID)
        vm.onCandidateToggled(BOB_DID)

        // When
        vm.onInviteClicked()
        advanceUntilIdle()

        // Then the cancellation ends the work: no member is marked failed and no later invite runs
        assertTrue(vm.uiState.value.failedDids.isEmpty())
        assertFalse(vm.uiState.value.allInvitesFailed)
        verify(sendGroupInviteUseCase, never()).invoke(eq(GROUP_ID), eq(BOB_DID), any())
    }

    @Test
    fun `should open the group chat without inviting anyone when skipped`() = runTest {
        // Given
        whenever(getConversationsUseCase()).thenReturn(
            flowOf(listOf(directConversation("c1", ALICE_DID, "Alice"))),
        )
        val vm = viewModel()
        advanceUntilIdle()

        // When
        vm.onSkipClicked()
        advanceUntilIdle()

        // Then
        verify(navigationHandler).navigate(eq("chat/$GROUP_ID"), any())
        verify(sendGroupInviteUseCase, never())(any(), any(), any())
    }

    @Test
    fun `should replace the previous collection rather than stack one when retried`() = runTest {
        // Given - a hot source, like the Room-backed flow in production: it never completes
        val source = MutableStateFlow(listOf(directConversation("c1", ALICE_DID, "Alice")))
        whenever(getConversationsUseCase()).thenReturn(source)
        val vm = viewModel()
        advanceUntilIdle()
        assertEquals(1, source.subscriptionCount.value)

        // When - the user retries twice
        vm.onRetryLoad()
        advanceUntilIdle()
        vm.onRetryLoad()
        advanceUntilIdle()

        // Then - each retry cancelled the collector before it before starting a new one
        assertEquals(
            "Every retry must cancel the previous collection",
            1,
            source.subscriptionCount.value,
        )

        // And the surviving collector is the live one
        source.value = listOf(
            directConversation("c1", ALICE_DID, "Alice"),
            directConversation("c2", BOB_DID, "Bob"),
        )
        advanceUntilIdle()
        assertEquals(listOf(ALICE_DID, BOB_DID), vm.uiState.first().candidates.map { it.pairwiseDid })
    }

    @Test
    fun `should mark people who already have an invite and still let them be picked`() = runTest {
        // Given - Bob was already invited to this group
        whenever(getGroupInviteStandingUseCase(GROUP_ID)).thenReturn(GroupInviteStanding(invitedPairwiseDids = setOf(BOB_DID)))
        whenever(getConversationsUseCase()).thenReturn(
            flowOf(
                listOf(
                    directConversation("c1", ALICE_DID, "Alice"),
                    directConversation("c2", BOB_DID, "Bob"),
                ),
            ),
        )
        val vm = viewModel()
        advanceUntilIdle()

        // Then - he stays visible so he is still findable, but flagged
        val state = vm.uiState.first()
        assertEquals(listOf(ALICE_DID, BOB_DID), state.candidates.map { it.pairwiseDid })
        assertTrue(state.isAlreadyInvited(BOB_DID))
        assertFalse(state.isAlreadyInvited(ALICE_DID))

        // When - the user taps him anyway
        vm.onCandidateToggled(BOB_DID)

        // Then - the tap selects him, to send the same invite again
        assertEquals(setOf(BOB_DID), vm.uiState.first().selectedDids)
    }

    @Test
    fun `should show a current member as already in the group`() = runTest {
        // Given - Bob is a current member of this group
        whenever(getGroupInviteStandingUseCase(GROUP_ID)).thenReturn(GroupInviteStanding(memberPairwiseDids = setOf(BOB_DID)))
        whenever(getConversationsUseCase()).thenReturn(
            flowOf(
                listOf(
                    directConversation("c1", ALICE_DID, "Alice"),
                    directConversation("c2", BOB_DID, "Bob"),
                ),
            ),
        )
        val vm = viewModel()
        advanceUntilIdle()

        // Then - he stays visible, flagged as a member rather than as somebody we invited
        val state = vm.uiState.first()
        assertEquals(listOf(ALICE_DID, BOB_DID), state.candidates.map { it.pairwiseDid })
        assertTrue(state.isAlreadyInGroup(BOB_DID))
        assertFalse(state.isAlreadyInvited(BOB_DID))
        assertFalse(state.isAlreadyInGroup(ALICE_DID))

        // When - the user taps him anyway
        vm.onCandidateToggled(BOB_DID)

        // Then - the tap is inert
        assertTrue(vm.uiState.first().selectedDids.isEmpty())
    }

    @Test
    fun `should start a new group with the same members with our contacts among them picked, and keep a restored selection`() = runTest {
        // Bob is a contact and was a member of the old group, Alice is a contact who was not, Dave was a member we have no chat with
        whenever(getConversationsUseCase()).thenReturn(flowOf(listOf(directConversation("c1", ALICE_DID, "Alice"), directConversation("c2", BOB_DID, "Bob"))))
        whenever(getGroupMembersUseCase("group-old")).thenReturn(flowOf(listOf(GroupMember("Bob", "did:key:zBob", chatId = "c2"), GroupMember("Dave", "did:key:zDave"))))

        val cases = listOf<Pair<ArrayList<String>?, Set<String>>>(null to setOf(BOB_DID), arrayListOf(ALICE_DID) to setOf(ALICE_DID))
        for ((restored, picked) in cases) {
            val saved = mutableMapOf<String, Any?>(GroupMembersViewModel.ARG_GROUP_ID to GROUP_ID, Destinations.SAME_MEMBERS_ARG to "group-old")
            restored?.let { saved[GroupMembersViewModel.KEY_SELECTED_DIDS] = it }

            val vm = viewModel(saved = SavedStateHandle(saved))
            advanceUntilIdle()

            assertEquals(picked, vm.uiState.first().selectedDids)
            assertTrue(vm.uiState.first().contactsOnly)
        }
    }

    @Test
    fun `should drop a restored selection of somebody already in the group`() = runTest {
        // Given - Bob was selected before process death, and turns out to be in the group
        whenever(getGroupInviteStandingUseCase(GROUP_ID)).thenReturn(GroupInviteStanding(memberPairwiseDids = setOf(BOB_DID)))
        whenever(getConversationsUseCase()).thenReturn(
            flowOf(listOf(directConversation("c2", BOB_DID, "Bob"))),
        )

        // When
        val vm = GroupMembersViewModel(
            getConversationsUseCase = getConversationsUseCase,
            getGroupInviteStandingUseCase = getGroupInviteStandingUseCase,
            sendGroupInviteUseCase = sendGroupInviteUseCase,
            getGroupMembersUseCase = getGroupMembersUseCase,
            navigationHandler = navigationHandler,
            notifier = notifier,
            savedStateHandle = SavedStateHandle(
                mapOf(
                    GroupMembersViewModel.ARG_GROUP_ID to GROUP_ID,
                    GroupMembersViewModel.KEY_SELECTED_DIDS to arrayListOf(BOB_DID),
                ),
            ),
            spacing = ChatSpacing({ false }, Random(1)),
            appScope = CoroutineScope(mainDispatcherRule.testDispatcher),
        )
        advanceUntilIdle()

        // Then - "Invite" cannot send him a second way in
        assertTrue(vm.uiState.first().selectedDids.isEmpty())
    }

    @Test
    fun `should mark a member the creator removed as not pickable`() = runTest {
        // Given - the group's creator removed Bob, and we are not the creator
        whenever(getGroupInviteStandingUseCase(GROUP_ID)).thenReturn(GroupInviteStanding(removedPairwiseDids = setOf(BOB_DID)))
        whenever(getConversationsUseCase()).thenReturn(
            flowOf(
                listOf(
                    directConversation("c1", ALICE_DID, "Alice"),
                    directConversation("c2", BOB_DID, "Bob"),
                ),
            ),
        )
        val vm = viewModel()
        advanceUntilIdle()

        // Then - he stays visible, flagged with why, and neither invited nor a member
        val state = vm.uiState.first()
        assertEquals(listOf(ALICE_DID, BOB_DID), state.candidates.map { it.pairwiseDid })
        assertTrue(state.isRemovedByCreator(BOB_DID))
        assertFalse(state.isAlreadyInvited(BOB_DID))
        assertFalse(state.isAlreadyInGroup(BOB_DID))
        assertFalse(state.isPickable(BOB_DID))
        assertTrue(state.isPickable(ALICE_DID))

        // When - the user taps him anyway
        vm.onCandidateToggled(BOB_DID)

        // Then - the tap is inert, and nothing is sent to him
        assertTrue(vm.uiState.first().selectedDids.isEmpty())
        verify(sendGroupInviteUseCase, never()).invoke(eq(GROUP_ID), eq(BOB_DID), any())
    }

    @Test
    fun `should drop a restored selection of somebody the creator removed`() = runTest {
        // Given - Bob was selected before process death, and the creator has removed him since
        whenever(getGroupInviteStandingUseCase(GROUP_ID)).thenReturn(GroupInviteStanding(removedPairwiseDids = setOf(BOB_DID)))
        whenever(getConversationsUseCase()).thenReturn(
            flowOf(listOf(directConversation("c2", BOB_DID, "Bob"))),
        )

        // When
        val vm = GroupMembersViewModel(
            getConversationsUseCase = getConversationsUseCase,
            getGroupInviteStandingUseCase = getGroupInviteStandingUseCase,
            sendGroupInviteUseCase = sendGroupInviteUseCase,
            getGroupMembersUseCase = getGroupMembersUseCase,
            navigationHandler = navigationHandler,
            notifier = notifier,
            savedStateHandle = SavedStateHandle(
                mapOf(
                    GroupMembersViewModel.ARG_GROUP_ID to GROUP_ID,
                    GroupMembersViewModel.KEY_SELECTED_DIDS to arrayListOf(BOB_DID),
                ),
            ),
            spacing = ChatSpacing({ false }, Random(1)),
            appScope = CoroutineScope(mainDispatcherRule.testDispatcher),
        )
        advanceUntilIdle()

        // Then
        assertTrue(vm.uiState.first().selectedDids.isEmpty())
    }

    @Test
    fun `should offer a contact nothing marks, like a member who left, for a fresh invite`() = runTest {
        // Given - Bob left the group: the standing marks nobody
        whenever(getConversationsUseCase()).thenReturn(
            flowOf(listOf(directConversation("c2", BOB_DID, "Bob"))),
        )
        whenever(sendGroupInviteUseCase(eq(GROUP_ID), eq(BOB_DID), any()))
            .thenReturn(Result.success(groupInvite(BOB_DID)))
        val vm = viewModel()
        advanceUntilIdle()
        assertTrue(vm.uiState.first().isPickable(BOB_DID))

        // When
        vm.onCandidateToggled(BOB_DID)
        vm.onInviteClicked()
        advanceUntilIdle()

        // Then
        verify(sendGroupInviteUseCase).invoke(eq(GROUP_ID), eq(BOB_DID), any())
    }

    @Test
    fun `should mark a member as invited once their invite succeeds`() = runTest {
        // Given
        whenever(getConversationsUseCase()).thenReturn(
            flowOf(listOf(directConversation("c1", ALICE_DID, "Alice"))),
        )
        whenever(sendGroupInviteUseCase(eq(GROUP_ID), any(), any()))
            .thenReturn(Result.success(groupInvite(ALICE_DID)))
        val vm = viewModel()
        advanceUntilIdle()
        vm.onCandidateToggled(ALICE_DID)

        // When
        vm.onInviteClicked()
        advanceUntilIdle()

        // Then - re-entering the picker from the chat header will not offer them again
        assertTrue(vm.uiState.first().isAlreadyInvited(ALICE_DID))
    }

    @Test
    fun `should still show candidates when the standing lookup fails`() = runTest {
        // Given - the lookup is a hint, not a precondition
        whenever(getGroupInviteStandingUseCase(GROUP_ID)).thenThrow(IllegalStateException("db closed"))
        whenever(getConversationsUseCase()).thenReturn(
            flowOf(listOf(directConversation("c1", ALICE_DID, "Alice"))),
        )

        // When
        val vm = viewModel()
        advanceUntilIdle()

        // Then
        val state = vm.uiState.first()
        assertEquals(listOf(ALICE_DID), state.candidates.map { it.pairwiseDid })
        assertFalse(state.loadFailed)
        assertTrue(state.invitedDids.isEmpty())
        assertTrue(state.memberDids.isEmpty())
        assertTrue(state.removedDids.isEmpty())
    }

    private fun directConversation(
        id: String,
        otherDid: String,
        otherName: String,
        status: ConversationStatus = ConversationStatus.ACTIVE,
    ) = Conversation(
        id = id,
        name = null,
        participants = listOf(
            Participant(
                userId = otherDid,
                displayName = otherName,
                avatarUrl = null,
                role = ParticipantRole.MEMBER,
                joinedAt = 0L,
                isCurrentUser = false,
            ),
            Participant(
                userId = "did:peer:me",
                displayName = "Me",
                avatarUrl = null,
                role = ParticipantRole.MEMBER,
                joinedAt = 0L,
                isCurrentUser = true,
            ),
        ),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = ConversationType.DIRECT,
        status = status,
        avatarUrl = null,
    )

    private fun groupConversation(id: String, name: String) = Conversation(
        id = id,
        name = name,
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

    private fun groupInvite(inviteeDid: String) = GroupInvite(
        id = "invite-$inviteeDid",
        groupId = GROUP_ID,
        inviteeContactId = inviteeDid,
        inviterGroupDid = "did:peer:my-group-did",
        nonce = "nonce",
        contactName = "Someone",
        createdAt = 0L,
        status = GroupInviteStatus.PENDING,
    )

    @Test
    fun `every invite of a round is stored as waiting before the first one goes`() = runTest {
        whenever(getConversationsUseCase()).thenReturn(flowOf(listOf(directConversation("c1", ALICE_DID, "Alice"), directConversation("c2", BOB_DID, "Bob"))))
        whenever(sendGroupInviteUseCase(eq(GROUP_ID), any(), any())).thenReturn(Result.success(groupInvite(ALICE_DID)))
        val vm = viewModel(ChatSpacing({ true }, Random(1)))
        advanceUntilIdle()
        vm.onCandidateToggled(ALICE_DID)
        vm.onCandidateToggled(BOB_DID)

        vm.onInviteClicked()
        advanceUntilIdle()

        org.mockito.kotlin.inOrder(sendGroupInviteUseCase) {
            verify(sendGroupInviteUseCase).queue(GROUP_ID, listOf(ALICE_DID to "Alice", BOB_DID to "Bob"))
            verify(sendGroupInviteUseCase).invoke(GROUP_ID, ALICE_DID, "Alice")
        }
    }
}
