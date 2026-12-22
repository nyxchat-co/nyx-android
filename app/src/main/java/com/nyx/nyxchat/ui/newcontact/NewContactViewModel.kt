package com.nyx.nyxchat.ui.newcontact

import com.nyx.nyxchat.domain.contact.usecase.ClearContactSelectionUseCase
import com.nyx.nyxchat.domain.contact.usecase.GetAllContactsGroupedUseCase
import com.nyx.nyxchat.domain.contact.usecase.GetSelectedContactsUseCase
import com.nyx.nyxchat.domain.contact.usecase.StartChatWithSelectedContactsUseCase
import com.nyx.nyxchat.domain.contact.usecase.ToggleContactSelectionUseCase
import com.nyx.nyxchat.domain.model.ContactFilter
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.leaveNewContact
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject

/**
 * ViewModel for NewContactScreen following Clean Architecture + MVVM pattern
 *
 * Business Logic:
 * 1. Load contacts grouped alphabetically
 * 2. Handle filter tab changes (Contacts, Scan code, Generate code)
 * 3. Handle contact selection/deselection
 * 4. Manage selected contacts state
 * 5. Handle start chat action with selected contacts
 */
@HiltViewModel
class NewContactViewModel @Inject constructor(
    private val getAllContactsGroupedUseCase: GetAllContactsGroupedUseCase,
    private val toggleContactSelectionUseCase: ToggleContactSelectionUseCase,
    private val getSelectedContactsUseCase: GetSelectedContactsUseCase,
    private val clearContactSelectionUseCase: ClearContactSelectionUseCase,
    private val startChatWithSelectedContactsUseCase: StartChatWithSelectedContactsUseCase,
    private val navigationHandler: NavigationHandler,
) : BaseViewModel() {

    private val _uiState = MutableStateFlow(NewContactUiState())
    val uiState: StateFlow<NewContactUiState> = _uiState.asStateFlow()

    init {
        loadContacts()
    }

    /**
     * Load all contacts grouped alphabetically
     */
    private fun loadContacts() {
        launchWithErrorHandling(showGlobalBanner = false) {
            _uiState.value = _uiState.value.copy(isLoading = true, error = null)

            try {
                clearContactSelectionUseCase()
                val contactGroups = getAllContactsGroupedUseCase(Unit)
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    contactGroups = contactGroups,
                    currentFilter = if (contactGroups.isEmpty()) ContactFilter.SCAN_CODE else _uiState.value.currentFilter,
                )
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    error = e.message,
                )
                handleError(e)
            }
        }
    }

    /**
     * Handle filter tab selection
     */
    fun onFilterSelected(filter: ContactFilter) {
        _uiState.value = _uiState.value.copy(currentFilter = filter)
    }

    /**
     * Handle contact item click - toggle selection
     */
    fun onContactClicked(contactId: String) {
        launchWithErrorHandling(showGlobalBanner = true) {
            try {
                val updatedContact = toggleContactSelectionUseCase(contactId)

                // Reload contacts to reflect selection changes
                val contactGroups = getAllContactsGroupedUseCase(Unit)
                val selectedContacts = getSelectedContactsUseCase()

                _uiState.value = _uiState.value.copy(
                    contactGroups = contactGroups,
                    selectedContacts = selectedContacts,
                    hasSelectedContacts = selectedContacts.isNotEmpty(),
                )
            } catch (e: Exception) {
                handleError(e)
            }
        }
    }

    /**
     * Handle start chat button click
     */
    fun onStartChatClicked() {
        launchWithErrorHandling(showGlobalBanner = true) {
            try {
                val conversationId = startChatWithSelectedContactsUseCase()

                // Navigate to the new chat
                navigationHandler.navigate(Destinations.chatRoute(conversationId)) { leaveNewContact() }
            } catch (e: Exception) {
                handleError(e)
            }
        }
    }
}
