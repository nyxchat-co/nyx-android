package com.nyx.nyxchat.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.domain.model.ChatFilter

/** The chat list's filter, as a [FilterChip]. */
@Composable
fun FilterButton(
    filter: ChatFilter,
    isSelected: Boolean,
    onClick: (ChatFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    FilterChip(
        text = stringResource(getFilterDisplayNameRes(filter)),
        selected = isSelected,
        onClick = { onClick(filter) },
        modifier = modifier,
    )
}

/**
 * Get the string resource ID for a chat filter display name
 */
private fun getFilterDisplayNameRes(filter: ChatFilter): Int = when (filter) {
    ChatFilter.ALL -> com.nyx.nyxchat.R.string.filter_all
    ChatFilter.MESSAGES -> com.nyx.nyxchat.R.string.filter_messages
    ChatFilter.GROUPS -> com.nyx.nyxchat.R.string.filter_groups
    ChatFilter.UNREAD -> com.nyx.nyxchat.R.string.filter_unread
}
