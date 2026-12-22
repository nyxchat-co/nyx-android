package com.nyx.nyxchat.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.MutedMark
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked

/**
 * Chat header with conversation info and actions.
 *
 * In a group the title/subtitle block is tappable and opens the member list.
 *
 * @param subtitle second line under the title, or null to render the title alone.
 * @param avatar image drawn before the title: a person's or group's avatar, or the organisation's
 *   logo for a whistle.
 */
@Composable
internal fun ChatHeader(
    title: String,
    subtitle: String?,
    avatar: @Composable () -> Unit,
    isGroup: Boolean,
    isMuted: Boolean,
    isMailbox: Boolean = false,
    onBackClick: () -> Unit,
    onHeaderClick: () -> Unit,
    onMoreClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val openMembersLabel = stringResource(R.string.content_desc_group_open_members)
    val mutedLabel = stringResource(R.string.chat_muted_label)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Back button
        IconButton(
            onClick = onBackClick,
            modifier = Modifier
                .size(Dimensions.minTouchTarget)
                .semantics { role = Role.Button },
        ) {
            NyxIcon(
                glyph = NyxIcons.ChevronLeft,
                contentDescription = stringResource(R.string.chat_back),
                tint = NyxTheme.colors.content,
                modifier = Modifier.size(24.dp),
            )
        }

        Row(
            modifier = Modifier
                .weight(1f)
                .then(
                    if (isGroup) {
                        Modifier
                            .clickable(onClickLabel = openMembersLabel, onClick = onHeaderClick)
                            .semantics { role = Role.Button }
                    } else {
                        Modifier
                    },
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Avatar
            avatar()

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                // Conversation name - Bricolage Grotesque 16sp with -0.8px letter spacing
                Row(
                    modifier = Modifier.semantics(mergeDescendants = true) {
                        if (isMuted) stateDescription = mutedLabel
                    },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
                ) {
                    Text(
                        text = title,
                        fontFamily = BricolageGrotesque,
                        fontWeight = FontWeight.Normal,
                        fontSize = 16.sp,
                        letterSpacing = tracked((-0.8).sp),
                        color = NyxTheme.colors.content,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (isMuted) {
                        MutedMark(contentDescription = null)
                    }
                    if (isMailbox) {
                        NyxIcon(
                            glyph = NyxIcons.Mask,
                            contentDescription = stringResource(R.string.max_anonymity_chat_label),
                            tint = NyxTheme.colors.contentSecondary,
                            modifier = Modifier.size(Dimensions.statusIconSize),
                        )
                    }
                }

                // Member count for groups - Inter Regular 12sp.
                // Deliberately not NyxTheme.colors.onlineGreen: that token means "this person is online", and
                // a member count is not a presence signal.
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        fontFamily = Inter,
                        fontWeight = FontWeight.Normal,
                        fontSize = 12.sp,
                        color = NyxTheme.colors.contentSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // More options button
        IconButton(
            onClick = onMoreClick,
            modifier = Modifier
                .size(Dimensions.minTouchTarget)
                .semantics { role = Role.Button },
        ) {
            NyxIcon(
                glyph = NyxIcons.DotsVertical,
                contentDescription = stringResource(R.string.chat_more_options),
                tint = NyxTheme.colors.content,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}
