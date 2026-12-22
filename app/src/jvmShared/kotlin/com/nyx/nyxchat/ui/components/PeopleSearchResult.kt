package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.domain.model.RecentContact
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.tracked

/**
 * People search result item component. The name is the contact's name in the theme's text colour,
 * every match of the search term in the theme's secondary colour and bold.
 *
 * The name is the row's label: the avatar beside it carries no description of its own.
 */
@Composable
fun PeopleSearchResult(
    contact: RecentContact,
    searchQuery: String,
    onContactClick: (RecentContact) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onContactClick(contact) }
            .padding(0.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp), // 4 spacing units = 16dp
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Contact avatar - use displayName as seed for consistent avatar colors
        AvatarImage(
            seed = contact.displayName,
            imageUrl = contact.avatarUrl,
            size = 48.dp,
            cornerRadius = 16.dp,
        )

        // Contact name with search highlighting
        HighlightedText(
            text = contact.displayName,
            searchQuery = searchQuery.trim(),
            fontFamily = BricolageGrotesque,
            fontWeight = FontWeight.Normal,
            fontSize = 16.sp,
            letterSpacing = tracked((-0.8).sp),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}
