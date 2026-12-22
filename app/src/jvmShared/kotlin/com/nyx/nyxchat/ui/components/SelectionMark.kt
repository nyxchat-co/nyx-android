package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * The trailing mark of a row in a pick-one list: the [GlowCheckmark] for the chosen row, an empty
 * ring of the same disc size for the others, so every row shows that it can be chosen and none
 * changes size when the choice moves.
 *
 * It carries no semantics. The row is the radio button and speaks its own state, and a label here
 * would make the screen reader say "Selected" twice.
 */
@Composable
fun SelectionMark(selected: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.size(GlowCheckmarkDiscSize + GlowCheckmarkFrameSize),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            GlowCheckmark()
        } else {
            Box(
                Modifier
                    .size(GlowCheckmarkDiscSize)
                    .border(Dimensions.borderWidthThin, NyxTheme.colors.contentHint, CircleShape),
            )
        }
    }
}
