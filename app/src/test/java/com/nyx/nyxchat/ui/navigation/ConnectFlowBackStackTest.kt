package com.nyx.nyxchat.ui.navigation

import androidx.navigation.NavOptionsBuilder
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.contact.usecase.ClearContactSelectionUseCase
import com.nyx.nyxchat.domain.contact.usecase.GetAllContactsGroupedUseCase
import com.nyx.nyxchat.domain.contact.usecase.GetSelectedContactsUseCase
import com.nyx.nyxchat.domain.contact.usecase.StartChatWithSelectedContactsUseCase
import com.nyx.nyxchat.domain.contact.usecase.ToggleContactSelectionUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.leaveNewContact
import com.nyx.nyxchat.ui.newcontact.NewContactViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Where Back goes from a chat that a connection flow opened (`leaveNewContact`): the new-contact
 * screen (contacts, scanner, code) is no longer on the stack, so Back lands on the chat list or the
 * whistles list the flow began on, both being HOME's tabs.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ConnectFlowBackStackTest {

    private val testDispatcher = StandardTestDispatcher()
    private val navigationHandler: NavigationHandler = mock()
    private val getAllContactsGroupedUseCase: GetAllContactsGroupedUseCase = mock()
    private val getSelectedContactsUseCase: GetSelectedContactsUseCase = mock()
    private val startChatWithSelectedContactsUseCase: StartChatWithSelectedContactsUseCase = mock()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `should pop the new-contact screen with the chat, so Back returns to HOME`() {
        // Given - HOME, then the new-contact screen opened from a tab's FAB
        val stack = testNavController(RuntimeEnvironment.getApplication(), Destinations.HOME)
        stack.handleNavigationEvent(NavigationEvent.Navigate(Destinations.NEW_CONTACT))

        // When
        stack.handleNavigationEvent(NavigationEvent.Navigate(Destinations.chatRoute("c1")) { leaveNewContact() })

        // Then
        assertEquals(listOf(Destinations.HOME, Destinations.CHAT_ROUTE_WITH_MESSAGE), stack.screenRoutes)
        assertEquals(Destinations.HOME, stack.previousBackStackEntry?.destination?.route)
    }

    @Test
    fun `should open the new chat when the new-contact screen sits over another chat`() {
        // Given - an invite link opened the new-contact screen over the chat the user was reading
        val stack = testNavController(RuntimeEnvironment.getApplication(), Destinations.HOME)
        stack.handleNavigationEvent(NavigationEvent.Navigate(Destinations.chatRoute("x")))
        stack.handleNavigationEvent(NavigationEvent.Navigate(Destinations.NEW_CONTACT))

        // When
        stack.handleNavigationEvent(NavigationEvent.Navigate(Destinations.chatRoute("y")) { leaveNewContact() })

        // Then - the chat underneath is not taken for the new one
        assertEquals(
            listOf(Destinations.HOME, Destinations.CHAT_ROUTE_WITH_MESSAGE, Destinations.CHAT_ROUTE_WITH_MESSAGE),
            stack.screenRoutes,
        )
        assertEquals("y", stack.currentBackStackEntry?.arguments?.getString("conversationId"))
        assertEquals("x", stack.previousBackStackEntry?.arguments?.getString("conversationId"))
    }

    @Test
    fun `should leave the new-contact screen when a chat is started from the contact list`() = runTest {
        // Given - the contact list of the new-contact screen, with a contact picked
        whenever(getAllContactsGroupedUseCase(Unit)).thenReturn(emptyList())
        whenever(getSelectedContactsUseCase()).thenReturn(emptyList())
        whenever(startChatWithSelectedContactsUseCase()).thenReturn("conv_1_2")
        val viewModel = NewContactViewModel(
            getAllContactsGroupedUseCase = getAllContactsGroupedUseCase,
            toggleContactSelectionUseCase = mock<ToggleContactSelectionUseCase>(),
            getSelectedContactsUseCase = getSelectedContactsUseCase,
            clearContactSelectionUseCase = mock<ClearContactSelectionUseCase>(),
            startChatWithSelectedContactsUseCase = startChatWithSelectedContactsUseCase,
            navigationHandler = navigationHandler,
        )
        advanceUntilIdle()
        val stack = testNavController(RuntimeEnvironment.getApplication(), Destinations.HOME)
        stack.handleNavigationEvent(NavigationEvent.Navigate(Destinations.NEW_CONTACT))

        // When
        viewModel.onStartChatClicked()
        advanceUntilIdle()
        val options = argumentCaptor<NavOptionsBuilder.() -> Unit>()
        verify(navigationHandler).navigate(eq(Destinations.chatRoute("conv_1_2")), options.capture())
        stack.handleNavigationEvent(NavigationEvent.Navigate(Destinations.chatRoute("conv_1_2"), options.firstValue))

        // Then
        assertEquals(listOf(Destinations.HOME, Destinations.CHAT_ROUTE_WITH_MESSAGE), stack.screenRoutes)
    }
}
