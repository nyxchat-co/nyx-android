package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.RecentContact
import com.nyx.nyxchat.ui.chat.components.MessageItemDefaults
import com.nyx.nyxchat.ui.components.AvatarImage
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * Recent contacts section component.
 */
@Composable
fun RecentContactsSection(
    recentContacts: List<RecentContact>,
    onContactClick: (RecentContact) -> Unit,
    modifier: Modifier = Modifier,
    onContactLongClick: ((RecentContact) -> Unit)? = null,
) {
    if (recentContacts.isEmpty()) return

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp), // 3 spacing units = 12dp
    ) {
        // Section title
        Text(
            text = stringResource(R.string.search_recent),
            fontFamily = Inter,
            fontWeight = FontWeight.Light,
            fontSize = 14.sp,
            color = NyxTheme.colors.contentSecondary,
            lineHeight = 16.sp,
        )

        // Horizontal scrollable list of recent contacts
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(20.dp), // 5 spacing units = 20dp
            contentPadding = PaddingValues(0.dp),
        ) {
            items(
                items = recentContacts,
                key = { contact -> contact.userId },
            ) { contact ->
                Column(
                    modifier = Modifier
                        .width(Dimensions.avatarSizeMedium)
                        .combinedClickable(
                            onClick = { onContactClick(contact) },
                            onLongClick = { onContactLongClick?.invoke(contact) },
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
                ) {
                    // The name under it is the label, so the avatar carries no description of its own
                    AvatarImage(
                        name = contact.displayName,
                        seed = contact.avatarSeed,
                        imageUrl = contact.avatarUrl,
                        avatar = contact.avatar,
                        size = 52.dp,
                        cornerRadius = 16.dp,
                    )
                    Text(
                        text = contact.displayName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = MessageItemDefaults.BODY_ALPHA),
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
