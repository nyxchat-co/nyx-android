package com.nyx.nyxchat.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import dev.chrisbanes.haze.HazeState
import java.util.UUID

/**
 * Group Invite Modal - for accepting/rejecting incoming group invites.
 *
 * Shows the three things the decision hinges on: who invited you, which group, and what joining
 * exposes about you to the people already in it.
 *
 * @param groupName Name the inviter gave the group. Blank when the peer omitted it, in which case
 *   a neutral placeholder is shown rather than an empty field.
 * @param error String resource for an inline error, or null. A resource id rather than text: the
 *   app ships eleven locales, so the message is resolved here.
 */
@Composable
fun GroupInviteModal(
    inviterName: String,
    groupName: String,
    isLoading: Boolean,
    @StringRes error: Int?,
    onIgnore: () -> Unit,
    onDismiss: () -> Unit,
    onJoin: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    // No chat exists yet, so the colour comes from an id made for this sheet alone
    val avatarSeed = remember { UUID.randomUUID().toString() }
    val groupLabel = groupName.ifBlank { stringResource(R.string.group_unnamed) }

    BottomSheetModal(
        title = "",
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(24.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(top = 20.dp, bottom = 20.dp),
        ) {
            AvatarImage(
                name = groupLabel,
                seed = avatarSeed,
                size = Dimensions.avatarSizeLarge,
                cornerRadius = Dimensions.avatarCornerRadiusListItem,
            )

            // Read-only field naming the group being joined
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(NyxTheme.colors.content.copy(alpha = 0.08f))
                    .border(
                        width = 0.5.dp,
                        color = NyxTheme.colors.content.copy(alpha = 0.15f),
                        shape = RoundedCornerShape(12.dp),
                    )
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Text(
                    text = groupLabel,
                    fontFamily = BricolageGrotesque,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                    letterSpacing = tracked((-0.8).sp),
                    color = NyxTheme.colors.content,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Title and Description
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Dimensions.textGapTight),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(top = 20.dp),
        ) {
            // Title
            Text(
                text = stringResource(R.string.group_invite_title, inviterName),
                fontFamily = BricolageGrotesque,
                fontWeight = FontWeight.Normal,
                fontSize = 24.sp,
                letterSpacing = tracked((-1.2).sp),
                color = NyxTheme.colors.content,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )

            // Description
            Text(
                text = stringResource(R.string.group_invite_subtitle),
                fontFamily = Inter,
                fontWeight = FontWeight.Normal,
                fontSize = 16.sp,
                color = NyxTheme.colors.contentSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )

            // What the existing members will see once you join
            Text(
                text = stringResource(R.string.group_invite_member_hint),
                fontFamily = Inter,
                fontWeight = FontWeight.Normal,
                fontSize = 14.sp,
                color = NyxTheme.colors.content.copy(alpha = 0.6f),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = Dimensions.textGap - Dimensions.textGapTight),
            )

            // Error message if present
            error?.let { errorRes ->
                Text(
                    text = stringResource(errorRes),
                    fontFamily = Inter,
                    fontWeight = FontWeight.Normal,
                    fontSize = 14.sp,
                    color = NyxTheme.colors.errorText,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = Dimensions.textGap - Dimensions.textGapTight),
                )
            }
        }

        // Buttons Row
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 40.dp, top = Dimensions.sectionGap),
            verticalArrangement = Arrangement.spacedBy(Dimensions.buttonGap),
        ) {
            GlassButton(
                text = stringResource(R.string.group_invite_join),
                onClick = onJoin,
                enabled = !isLoading,
                fillMaxWidth = true,
                size = ButtonSize.Medium,
                fitOneLine = true,
            )
            FlatButton(
                text = stringResource(R.string.group_invite_ignore),
                onClick = onIgnore,
                enabled = !isLoading,
                fillMaxWidth = true,
                size = ButtonSize.Medium,
                fitOneLine = true,
            )
        }
    }
}
