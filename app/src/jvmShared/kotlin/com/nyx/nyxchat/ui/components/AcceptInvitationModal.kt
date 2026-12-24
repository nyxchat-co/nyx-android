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
 * Accept Connection Invitation Modal
 */
@Composable
fun AcceptInvitationModal(
    contactName: String,
    /** The note a word-code request came with, shown as plain text. */
    note: String?,
    /** The request came to a one-time word code: the copy says so and asks to accept only a known person. */
    fromCode: Boolean,
    isLoading: Boolean,
    /** String resource for the error to show, or null. Resolved here so it honours the locale. */
    @StringRes error: Int?,
    onIgnore: () -> Unit,
    onAccept: () -> Unit,
    hazeState: HazeState? = null,
    modifier: Modifier = Modifier,
) {
    // No chat exists yet, so the colour comes from an id made for this sheet alone
    val avatarSeed = remember { UUID.randomUUID().toString() }
    // While the accept runs (about 20 s at most, twice that behind an accept the invite outbox
    // is sending) the sheet stays up: a swipe, back press or tap outside would count as
    // Ignore, and the accept's result belongs on this modal.
    BottomSheetModal(
        title = "", // No title in BottomSheetModal header for this design
        onDismiss = { if (!isLoading) onIgnore() },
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
                name = contactName,
                seed = avatarSeed,
                size = Dimensions.avatarSizeLarge,
                cornerRadius = Dimensions.avatarCornerRadiusListItem,
            )

            if (fromCode) {
                Text(
                    text = stringResource(R.string.accept_invitation_code_from),
                    fontFamily = Inter,
                    fontWeight = FontWeight.Normal,
                    fontSize = 14.sp,
                    color = NyxTheme.colors.contentSecondary,
                    textAlign = TextAlign.Center,
                )
            }

            // Read-only contact name field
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
                    text = contactName,
                    fontFamily = BricolageGrotesque,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                    letterSpacing = tracked((-0.8).sp),
                    color = NyxTheme.colors.content,
                )
            }

            // What the requester wrote: peer text, so plain, with no links made of it
            if (!note.isNullOrBlank()) {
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
                        text = note,
                        fontFamily = Inter,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Normal,
                        color = NyxTheme.colors.content,
                    )
                }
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
                text = if (fromCode) stringResource(R.string.accept_invitation_code_title) else stringResource(R.string.accept_invitation_title, contactName),
                fontFamily = BricolageGrotesque,
                fontWeight = FontWeight.Normal,
                fontSize = 24.sp,
                letterSpacing = tracked((-1.2).sp), // tracking-[-1.2px]
                color = NyxTheme.colors.content,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )

            // Description
            Text(
                text = stringResource(if (fromCode) R.string.accept_invitation_code_description else R.string.accept_invitation_description),
                fontFamily = Inter,
                fontWeight = FontWeight.Normal,
                fontSize = 16.sp,
                color = NyxTheme.colors.contentSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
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

        // Buttons Row - side by side
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 40.dp, top = Dimensions.sectionGap),
            verticalArrangement = Arrangement.spacedBy(Dimensions.buttonGap),
        ) {
            GlassButton(
                text = stringResource(R.string.accept_invitation_accept),
                onClick = onAccept,
                enabled = !isLoading,
                fillMaxWidth = true,
                size = ButtonSize.Medium,
                fitOneLine = true,
            )
            FlatButton(
                text = stringResource(R.string.accept_invitation_ignore),
                onClick = onIgnore,
                enabled = !isLoading,
                fillMaxWidth = true,
                size = ButtonSize.Medium,
                fitOneLine = true,
            )
        }
    }
}
