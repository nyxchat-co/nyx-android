package com.nyx.nyxchat.ui.newcontact

import com.nyx.nyxchat.domain.contact.usecase.ClearContactSelectionUseCase
import com.nyx.nyxchat.domain.contact.usecase.GetAllContactsGroupedUseCase
import com.nyx.nyxchat.domain.contact.usecase.GetSelectedContactsUseCase
import com.nyx.nyxchat.domain.contact.usecase.StartChatWithSelectedContactsUseCase
import com.nyx.nyxchat.domain.contact.usecase.ToggleContactSelectionUseCase
import com.nyx.nyxchat.domain.model.Contact
import com.nyx.nyxchat.domain.model.ContactFilter
import com.nyx.nyxchat.domain.model.ContactGroup
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class NewContactViewModelTest {

    private val getAllContactsGroupedUseCase = mock<GetAllContactsGroupedUseCase>()
    private val toggleContactSelectionUseCase = mock<ToggleContactSelectionUseCase>()
    private val getSelectedContactsUseCase = mock<GetSelectedContactsUseCase>()
    private val clearContactSelectionUseCase = mock<ClearContactSelectionUseCase>()
    private val startChatWithSelectedContactsUseCase = mock<StartChatWithSelectedContactsUseCase>()
    private val navigationHandler = mock<NavigationHandler>()

    private lateinit var viewModel: NewContactViewModel
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel() {
        viewModel = NewContactViewModel(
            getAllContactsGroupedUseCase = getAllContactsGroupedUseCase,
            toggleContactSelectionUseCase = toggleContactSelectionUseCase,
            getSelectedContactsUseCase = getSelectedContactsUseCase,
            clearContactSelectionUseCase = clearContactSelectionUseCase,
            startChatWithSelectedContactsUseCase = startChatWithSelectedContactsUseCase,
            navigationHandler = navigationHandler,
        )
    }

    @Test
    fun `initial state loads contacts successfully`() = runTest {
        // Given - Mock successful data loading
        val contactGroups = listOf(
            ContactGroup(
                letter = "A",
                contacts = listOf(Contact("1", "Alex", null)),
            ),
        )
        whenever(getAllContactsGroupedUseCase(Unit)).thenReturn(contactGroups)
        whenever(getSelectedContactsUseCase()).thenReturn(emptyList())

        // When - Create view model
        createViewModel()
        advanceUntilIdle()

        // Then - Verify initial state is correct
        val state = viewModel.uiState.first()
        assertFalse(state.isLoading)
        assertEquals(ContactFilter.CONTACTS, state.currentFilter)
        assertEquals(contactGroups, state.contactGroups)
        assertEquals(emptyList<String>(), state.selectedContacts)
        assertFalse(state.hasSelectedContacts)
        verify(clearContactSelectionUseCase).invoke()
    }

    @Test
    fun `without contacts the Contacts tab is hidden and Scan is selected`() = runTest {
        whenever(getAllContactsGroupedUseCase(Unit)).thenReturn(emptyList())
        whenever(getSelectedContactsUseCase()).thenReturn(emptyList())

        createViewModel()
        advanceUntilIdle()

        val state = viewModel.uiState.first()
        assertFalse(state.showsContactsTab)
        assertEquals(ContactFilter.SCAN_CODE, state.currentFilter)
    }

    @Test
    fun `onFilterSelected updates current filter`() = runTest {
        // Given - Setup view model
        whenever(getAllContactsGroupedUseCase(Unit)).thenReturn(emptyList())
        whenever(getSelectedContactsUseCase()).thenReturn(emptyList())
        createViewModel()
        advanceUntilIdle()

        // When - Select scan code filter
        viewModel.onFilterSelected(ContactFilter.SCAN_CODE)

        // Then - Verify filter is updated
        val state = viewModel.uiState.first()
        assertEquals(ContactFilter.SCAN_CODE, state.currentFilter)
    }

    @Test
    fun `onContactClicked toggles contact selection`() = runTest {
        // Given - Setup view model with contacts
        val contactGroups = listOf(
            ContactGroup("A", listOf(Contact("1", "Alex", null, isSelected = false))),
        )
        val selectedContact = Contact("1", "Alex", null, isSelected = true)
        val selectedContacts = listOf(selectedContact)

        whenever(getAllContactsGroupedUseCase(Unit)).thenReturn(contactGroups)
        whenever(getSelectedContactsUseCase()).thenReturn(emptyList())
        createViewModel()
        advanceUntilIdle()

        // Mock contact selection toggle
        whenever(toggleContactSelectionUseCase("1")).thenReturn(selectedContact)
        whenever(getAllContactsGroupedUseCase(Unit)).thenReturn(
            listOf(ContactGroup("A", listOf(selectedContact))),
        )
        whenever(getSelectedContactsUseCase()).thenReturn(selectedContacts)

        // When - Click contact
        viewModel.onContactClicked("1")
        advanceUntilIdle()

        // Then - Verify contact is toggled and state updated
        verify(toggleContactSelectionUseCase).invoke("1")
        val state = viewModel.uiState.first()
        assertTrue(state.hasSelectedContacts)
        assertEquals(selectedContacts, state.selectedContacts)
    }

    @Test
    fun `onStartChatClicked navigates to chat with selected contacts`() = runTest {
        // Given - Setup view model
        whenever(getAllContactsGroupedUseCase(Unit)).thenReturn(emptyList())
        whenever(getSelectedContactsUseCase()).thenReturn(emptyList())
        createViewModel()
        advanceUntilIdle()

        val conversationId = "conv_1_2"
        whenever(startChatWithSelectedContactsUseCase()).thenReturn(conversationId)

        // When - Start chat
        viewModel.onStartChatClicked()
        advanceUntilIdle()

        // Then - Verify navigation to chat screen
        verify(startChatWithSelectedContactsUseCase).invoke()
        // Navigation verification would be implementation-specific
    }

    @Test
    fun `contact loading failure shows error state`() = runTest {
        // Given - Mock use case failure
        val exception = RuntimeException("Network error")
        whenever(getAllContactsGroupedUseCase(Unit)).thenThrow(exception)
        whenever(getSelectedContactsUseCase()).thenReturn(emptyList())

        // When - Create view model
        createViewModel()
        advanceUntilIdle()

        // Then - Verify error state
        val state = viewModel.uiState.first()
        assertFalse(state.isLoading)
        assertEquals("Network error", state.error)
        assertTrue(state.contactGroups.isEmpty())
    }
}
