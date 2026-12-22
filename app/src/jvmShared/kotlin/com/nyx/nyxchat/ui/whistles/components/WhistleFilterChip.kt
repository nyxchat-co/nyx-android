package com.nyx.nyxchat.ui.whistles.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.FilterChip
import com.nyx.nyxchat.ui.theme.Dimensions

/**
 * One kind, topic, language or country filter, on or off.
 *
 * Accessibility notes:
 * - `Role.Checkbox` plus an explicit `stateDescription`, because the only visual difference
 *   between on and off is the fill, which a screen reader cannot see.
 * - The tappable box is at least `Dimensions.minTouchTarget` tall while the pill stays
 *   `Dimensions.chipHeight`, so the 48.dp target is met without fattening the design.
 */
@Composable
fun WhistleFilterChip(
    label: String,
    selected: Boolean,
    onSelectedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectedLabel = stringResource(R.string.whistles_filter_state_selected)
    val unselectedLabel = stringResource(R.string.whistles_filter_state_not_selected)

    Box(
        modifier = modifier
            .semantics(mergeDescendants = true) {
                role = Role.Checkbox
                stateDescription = if (selected) selectedLabel else unselectedLabel
            }
            .heightIn(min = Dimensions.minTouchTarget),
        contentAlignment = Alignment.Center,
    ) {
        FilterChip(text = label, selected = selected, onClick = { onSelectedChange(!selected) })
    }
}
