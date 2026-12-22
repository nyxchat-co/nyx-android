package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme

/** Lazy-list key of the "Archived" row that ends the chat and whistle lists. */
const val ARCHIVED_ROW_KEY = "archived_row"

/** A row of a chat list that opens another list: the hidden chats, the archive. */
@Composable
fun ListEntryRow(
    icon: NyxGlyph,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = Dimensions.minTouchTarget)
            .clickable(onClickLabel = label, role = Role.Button, onClick = onClick)
            .padding(horizontal = Dimensions.contentPaddingHorizontal, vertical = Dimensions.listItemVerticalPadding),
        horizontalArrangement = Arrangement.spacedBy(Dimensions.listItemSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NyxIcon(
            glyph = icon,
            contentDescription = null,
            modifier = Modifier.size(Dimensions.iconSizeMedium),
            tint = NyxTheme.colors.content,
        )
        Text(
            text = label,
            fontSize = 16.sp,
            fontFamily = Inter,
            fontWeight = FontWeight.Medium,
            color = NyxTheme.colors.content,
        )
    }
}
