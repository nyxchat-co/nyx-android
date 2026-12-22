package com.nyx.nyxchat.ui

import androidx.navigation.NavOptionsBuilder
import androidx.navigation.navOptions
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.chats.usecase.FilterConversationsUseCase
import com.nyx.nyxchat.domain.chats.usecase.GetConversationsUseCase
import com.nyx.nyxchat.domain.chats.usecase.SearchConversationsUseCase
import com.nyx.nyxchat.domain.conversation.usecase.GetConversationForContactUseCase
import com.nyx.nyxchat.domain.conversation.usecase.OpenNoteToSelfUseCase
import com.nyx.nyxchat.domain.devices.PlatformCapabilities
import com.nyx.nyxchat.domain.group.usecase.GetGroupsWeWereRemovedFromUseCase
import com.nyx.nyxchat.domain.group.usecase.GetLeftGroupMemberNamesUseCase
import com.nyx.nyxchat.domain.hidden.HiddenReveal
import com.nyx.nyxchat.domain.hidden.usecase.MatchHiddenCodeUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.pay.PaywallGate
import com.nyx.nyxchat.domain.search.usecase.GetRecentContactsUseCase
import com.nyx.nyxchat.domain.search.usecase.SearchMessagesUseCase
import com.nyx.nyxchat.domain.search.usecase.SearchPeopleUseCase
import com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase
import com.nyx.nyxchat.testUser
import com.nyx.nyxchat.ui.chats.ChatsViewModel
import com.nyx.nyxchat.ui.modal.GlobalModalManager
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.security.typePin
import com.nyx.nyxchat.ui.selection.ConversationSelection
import com.nyx.nyxchat.ui.selection.SelectionTestRig
import com.nyx.nyxchat.ui.whistles.WhistlesViewModel
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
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
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The four choices of the new-conversation sheet, through the real [ChatsViewModel] and
 * [WhistlesViewModel]: both tabs open the same sheet, so a choice leads to the same place from
 * either.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class NewConversationChoicesTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private enum class Tab { CHATS, WHISTLES }

    private enum class Choice { NEW_CHAT, NEW_GROUP, NEW_WHISTLE, NOTE_TO_SELF }

    /** A tab's sheet: the view model's way to open it, ask whether it is open, and pick a choice. */
    private class Sheet(
        val open: () -> Unit,
        val isOpen: () -> Boolean,
        val picks: Map<Choice, () -> Unit>,
        val selection: ConversationSelection,
    ) {
        fun pick(choice: Choice) = picks.getValue(choice)()
    }

    /** The collaborators both view models are built over, and the view models. */
    private inner class Rig(noteIsHidden: Boolean = false, isCodeSet: Boolean = true) {
        val navigationHandler: NavigationHandler = mock()
        val globalModalManager: GlobalModalManager = mock()

        /** Holds the answer of [openNoteToSelf] back until a test lets it through. */
        val noteAnswer = CompletableDeferred<Unit>()
        val openNoteToSelf: OpenNoteToSelfUseCase = mock {
            onBlocking { invoke() } doSuspendableAnswer {
                noteAnswer.await()
                Conversation.noteToSelf(id = NOTE_ID).copy(isHidden = noteIsHidden)
            }
        }
        private val routes = NewConversationRoutes(navigationHandler, globalModalManager, openNoteToSelf, PaywallGate.Open)
        private val selection = SelectionTestRig(mainDispatcherRule.testDispatcher, isCodeSet)

        fun sheet(tab: Tab): Sheet = when (tab) {
            Tab.CHATS -> chatsViewModel().let { vm ->
                Sheet(
                    open = vm::onStartNewChat,
                    isOpen = { vm.uiState.value.showNewChatChooser },
                    picks = mapOf(
                        Choice.NEW_CHAT to vm::onNewDirectChatSelected,
                        Choice.NEW_GROUP to vm::onNewGroupSelected,
                        Choice.NEW_WHISTLE to vm::onNewWhistleSelected,
                        Choice.NOTE_TO_SELF to vm::onNewNoteToSelfSelected,
                    ),
                    selection = vm.selection,
                )
            }
            Tab.WHISTLES -> whistlesViewModel().let { vm ->
                Sheet(
                    open = vm::onStartNewChat,
                    isOpen = { vm.uiState.value.showNewChatChooser },
                    picks = mapOf(
                        Choice.NEW_CHAT to vm::onNewDirectChatSelected,
                        Choice.NEW_GROUP to vm::onNewGroupSelected,
                        Choice.NEW_WHISTLE to vm::onNewWhistleSelected,
                        Choice.NOTE_TO_SELF to vm::onNewNoteToSelfSelected,
                    ),
                    selection = vm.selection,
                )
            }
        }

        private fun whistlesViewModel(): WhistlesViewModel {
            val conversations: GetConversationsUseCase = mock()
            runBlocking { whenever(conversations()).thenReturn(flowOf(emptyList())) }
            return WhistlesViewModel(conversations, navigationHandler, routes, selection.factory)
        }

        private fun chatsViewModel(): ChatsViewModel {
            val getUserProfile: GetUserProfileUseCase = mock()
            val getConversations: GetConversationsUseCase = mock()
            val getRecentContacts: GetRecentContactsUseCase = mock()
            val searchPeople: SearchPeopleUseCase = mock()
            val searchMessages: SearchMessagesUseCase = mock()
            val getLeftGroupMemberNames: GetLeftGroupMemberNamesUseCase = mock()
            val getGroupsWeWereRemovedFrom: GetGroupsWeWereRemovedFromUseCase = mock()
            val matchHiddenCode: MatchHiddenCodeUseCase = mock()
            runBlocking {
                whenever(getUserProfile()).thenReturn(GetUserProfileUseCase.Result.Success(testUser("Me")))
                whenever(getConversations()).thenReturn(flowOf(emptyList()))
                whenever(getRecentContacts()).thenReturn(flowOf(emptyList()))
                whenever(getLeftGroupMemberNames()).thenReturn(flowOf(emptyMap()))
                whenever(getGroupsWeWereRemovedFrom()).thenReturn(flowOf(emptySet()))
                whenever(searchPeople(any())).thenReturn(flowOf(emptyList()))
                whenever(searchMessages(any())).thenReturn(flowOf(emptyList()))
                whenever(matchHiddenCode(any())).thenReturn(false)
            }
            return ChatsViewModel(
                getUserProfile,
                getConversations,
                mock<FilterConversationsUseCase>(),
                mock<SearchConversationsUseCase>(),
                getRecentContacts,
                searchPeople,
                searchMessages,
                mock<GetConversationForContactUseCase>(),
                getLeftGroupMemberNames,
                getGroupsWeWereRemovedFrom,
                navigationHandler,
                routes,
                matchHiddenCode,
                HiddenReveal(),
                selection.factory,
                PlatformCapabilities,
            )
        }
    }

    @Test
    fun `every choice routes the same from the Chats tab and the Whistles tab, and closes the sheet`() = runTest {
        // The route each choice opens; the group has none, it hands off to the modal
        val routeOf = mapOf(
            Choice.NEW_CHAT to Destinations.NEW_CONTACT,
            Choice.NEW_WHISTLE to Destinations.ORG_DIRECTORY,
            Choice.NOTE_TO_SELF to Destinations.chatRoute(NOTE_ID),
        )
        for (tab in Tab.entries) {
            for (choice in Choice.entries) {
                val rig = Rig().also { it.noteAnswer.complete(Unit) }
                val sheet = rig.sheet(tab)
                advanceUntilIdle()
                sheet.open()

                sheet.pick(choice)
                advanceUntilIdle()

                val case = "$tab, $choice"
                assertFalse(case, sheet.isOpen())
                val route = routeOf[choice]
                if (route == null) {
                    verify(rig.globalModalManager).showCreateGroupModal()
                    verifyNoInteractions(rig.navigationHandler)
                } else {
                    val options = argumentCaptor<NavOptionsBuilder.() -> Unit>()
                    verify(rig.navigationHandler).navigate(eq(route), options.capture())
                    verifyNoMoreInteractions(rig.navigationHandler)
                    verifyNoInteractions(rig.globalModalManager)
                    assertTrue(case, navOptions(options.firstValue).shouldLaunchSingleTop())
                }
            }
        }
    }

    @Test
    fun `a second tap on the note to self while the first is still answered opens it once, on both tabs`() = runTest {
        for (tab in Tab.entries) {
            val rig = Rig()
            val sheet = rig.sheet(tab)
            advanceUntilIdle()

            sheet.open()
            sheet.pick(Choice.NOTE_TO_SELF)
            runCurrent()
            sheet.open()
            sheet.pick(Choice.NOTE_TO_SELF)
            runCurrent()
            rig.noteAnswer.complete(Unit)
            advanceUntilIdle()

            verify(rig.navigationHandler).navigate(eq(Destinations.chatRoute(NOTE_ID)), any())
            verify(rig.navigationHandler, never()).navigate(eq(Destinations.NEW_CONTACT), any())
            runBlocking { verify(rig.openNoteToSelf).invoke() }
        }
    }

    @Test
    fun `a hidden note to self from the chooser opens only for the right code, on both tabs`() = runTest {
        for (tab in Tab.entries) {
            for (answer in listOf(SelectionTestRig.CODE, SelectionTestRig.WRONG_CODE, null)) {
                val rig = Rig(noteIsHidden = true).also { it.noteAnswer.complete(Unit) }
                val sheet = rig.sheet(tab)
                advanceUntilIdle()
                sheet.open()

                sheet.pick(Choice.NOTE_TO_SELF)
                advanceUntilIdle()

                val case = "$tab, code=$answer"
                assertTrue(case, sheet.selection.state.value.awaitingCode)
                verifyNoInteractions(rig.navigationHandler)

                if (answer == null) sheet.selection.onCodeDismissed() else sheet.selection.onCode(answer)
                advanceUntilIdle()

                assertFalse(case, sheet.selection.state.value.awaitingCode)
                if (answer == SelectionTestRig.CODE) {
                    verify(rig.navigationHandler).navigate(eq(Destinations.chatRoute(NOTE_ID)), any())
                } else {
                    verifyNoInteractions(rig.navigationHandler)
                }
            }
        }
    }

    @Test
    fun `a hidden note to self with no code set asks the PIN and a new code, then opens`() = runTest {
        for (tab in Tab.entries) {
            val rig = Rig(noteIsHidden = true, isCodeSet = false).also { it.noteAnswer.complete(Unit) }
            val sheet = rig.sheet(tab)
            advanceUntilIdle()

            sheet.pick(Choice.NOTE_TO_SELF)
            advanceUntilIdle()
            assertFalse("$tab", sheet.selection.state.value.awaitingCode)
            sheet.selection.stepUp.typePin()
            advanceUntilIdle()
            verifyNoInteractions(rig.navigationHandler)

            sheet.selection.onNewCode(SelectionTestRig.CODE, SelectionTestRig.CODE)
            advanceUntilIdle()

            verify(rig.navigationHandler).navigate(eq(Destinations.chatRoute(NOTE_ID)), any())
        }
    }

    private companion object {
        const val NOTE_ID = "note-1"
    }
}
