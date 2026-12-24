package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.domain.model.Contact
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked

/**
 * Contact item component.
 * Shows contact avatar, name, and selection state with glow effect for selected contacts.
 */
@Composable
fun ContactItem(
    contact: Contact,
    onClick: (Contact) -> Unit,
    modifier: Modifier = Modifier,
) {
    val backgroundColor = if (contact.isSelected) {
        NyxTheme.colors.content.copy(alpha = 0.05f)
    } else {
        Color.Transparent
    }

    if (contact.isSelected) {
        // Selected state - show with background and glow effect
        Row(
            modifier = modifier
                .fillMaxWidth()
                .background(backgroundColor, RoundedCornerShape(16.dp))
                .clickable { onClick(contact) }
                .padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 4.dp), // More padding on right
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Avatar
            AvatarImage(
                name = contact.displayName,
                seed = contact.id,
                avatar = contact.avatar,
                size = 48.dp,
            )

            // Contact name - flex to take available space
            Text(
                text = contact.displayName,
                fontSize = 16.sp,
                fontFamily = BricolageGrotesque,
                fontWeight = FontWeight.Normal,
                color = NyxTheme.colors.content,
                letterSpacing = tracked((-0.8).sp),
                modifier = Modifier.weight(1f),
            )

            GlowCheckmark()
        }
    } else {
        // Unselected state - simple row without background
        Row(
            modifier = modifier
                .fillMaxWidth()
                .clickable { onClick(contact) }
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Avatar
            AvatarImage(
                name = contact.displayName,
                seed = contact.id,
                avatar = contact.avatar,
                size = 48.dp,
            )

            // Contact name
            Text(
                text = contact.displayName,
                fontSize = 16.sp,
                fontFamily = BricolageGrotesque,
                fontWeight = FontWeight.Normal,
                color = NyxTheme.colors.content,
                letterSpacing = tracked((-0.8).sp),
            )
        }
    }
}
