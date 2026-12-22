package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.theme.Dimensions

/**
 * The row of filter chips under the Chats header: [FilterButton]s for the chat filters,
 * [SearchFilterButton]s for the search filters.
 *
 * A plain `Row` hands each chip what the chips before it left over, so the last chip of a long
 * row (the longest translation of "People", or a narrow phone) was cut to a few letters. This row
 * measures its chips with all the width they want and scrolls sideways when they do not fit, so
 * every chip keeps its whole label on one line.
 */
@Composable
fun FilterChipRow(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = Dimensions.contentPaddingHorizontal, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}
