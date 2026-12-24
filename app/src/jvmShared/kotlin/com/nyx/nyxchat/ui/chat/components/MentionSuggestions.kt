package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.ui.groupmembers.components.SelectableMemberRow
import com.nyx.nyxchat.ui.theme.Dimensions

/**
 * The members an `@` in the composer offers: [members] already filtered by what was typed, a few
 * at a time, one tap inserts the pick. A row shows the nickname; the pick inserts the group name, which is what is sent. With none left it says so, in place of the list.
 */
@Composable
internal fun MentionSuggestions(
    members: List<GroupMember>,
    onPick: (GroupMember) -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(R.string.mention_suggestions_a11y)
    Column(modifier = modifier.fillMaxWidth().semantics { contentDescription = label }) {
        if (members.isEmpty()) {
            Text(
                text = stringResource(R.string.mention_unknown_member),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                modifier = Modifier.padding(horizontal = Dimensions.contentPaddingHorizontal, vertical = Dimensions.listItemVerticalPadding),
            )
        }
        members.take(MAX_ROWS).forEach { member ->
            SelectableMemberRow(name = member.shownName, seed = member.avatarSeed, avatar = member.picture, isSelected = false, onToggle = { onPick(member) }, showsSelection = false)
        }
    }
}

private const val MAX_ROWS = 4
