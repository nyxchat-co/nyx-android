package com.nyx.nyxchat.ui.selection

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked

/**
 * The top bar of a list in selection mode: the close button that leaves it, the number of rows
 * selected and, unless [onSelectAll] is null, "Select all". The count is a live region, so TalkBack speaks each change.
 */
@Composable
fun SelectionTopBar(
    count: Int,
    onExit: () -> Unit,
    onSelectAll: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.contentPaddingHorizontal, vertical = Dimensions.tabHeaderVerticalPaddingCompact),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onExit) {
                NyxIcon(
                    glyph = NyxIcons.X,
                    contentDescription = stringResource(R.string.selection_exit),
                    modifier = Modifier.size(Dimensions.iconSizeMedium),
                    tint = NyxTheme.colors.content,
                )
            }
            Text(
                text = stringResource(R.string.selection_count, count),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                fontSize = 20.sp,
                color = NyxTheme.colors.content,
                fontWeight = FontWeight.Normal,
                letterSpacing = tracked((-1).sp),
                fontFamily = BricolageGrotesque,
            )
        }
        if (onSelectAll != null) {
            TextButton(onClick = onSelectAll) {
                Text(
                    text = stringResource(R.string.selection_select_all),
                    fontSize = 14.sp,
                    color = NyxTheme.colors.content,
                    fontFamily = Inter,
                )
            }
        }
    }
}
