package com.nyx.nyxchat.ui.newcontact

import com.nyx.nyxchat.domain.model.Contact
import com.nyx.nyxchat.domain.model.ContactFilter
import com.nyx.nyxchat.domain.model.ContactGroup

/**
 * UI state for the New Contact screen.
 * Represents the current state of contact selection and filtering.
 */
data class NewContactUiState(
    val isLoading: Boolean = true,
    val currentFilter: ContactFilter = ContactFilter.CONTACTS,
    val contactGroups: List<ContactGroup> = emptyList(),
    val selectedContacts: List<Contact> = emptyList(),
    val hasSelectedContacts: Boolean = false,
    val error: String? = null,
) {
    /** With no contacts and nothing failed, the tab would only lead to an empty list. */
    val showsContactsTab: Boolean get() = error != null || contactGroups.isNotEmpty()
}
