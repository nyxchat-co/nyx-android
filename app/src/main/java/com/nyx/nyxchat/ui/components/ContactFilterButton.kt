package com.nyx.nyxchat.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.ContactFilter

/** The contact list's filter, as a full-width [FilterChip]. */
@Composable
fun ContactFilterButton(
    filter: ContactFilter,
    isSelected: Boolean,
    onClick: (ContactFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    FilterChip(
        text = stringResource(getContactFilterDisplayNameRes(filter)),
        selected = isSelected,
        onClick = { onClick(filter) },
        modifier = modifier,
        fillMaxWidth = true,
    )
}

/**
 * Get the string resource ID for a contact filter display name
 */
private fun getContactFilterDisplayNameRes(filter: ContactFilter): Int = when (filter) {
    ContactFilter.CONTACTS -> R.string.contact_filter_contacts
    ContactFilter.SCAN_CODE -> R.string.contact_filter_scan_code
    ContactFilter.GENERATE_CODE -> R.string.contact_filter_generate_code
}
