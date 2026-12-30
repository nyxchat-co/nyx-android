package com.nyx.nyxchat.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.SearchFilter

/** The search filter, as a [FilterChip]. */
@Composable
fun SearchFilterButton(
    searchFilter: SearchFilter,
    isSelected: Boolean,
    onClick: (SearchFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    FilterChip(
        text = stringResource(getStringResource(searchFilter.displayNameKey)),
        selected = isSelected,
        onClick = { onClick(searchFilter) },
        modifier = modifier,
    )
}

/**
 * Helper function to convert string key to resource ID
 */
private fun getStringResource(key: String): Int = when (key) {
    "filter_messages" -> R.string.filter_messages
    "filter_groups" -> R.string.filter_groups
    "filter_people" -> R.string.filter_people
    "filter_all" -> R.string.filter_all
    else -> R.string.filter_messages
}
