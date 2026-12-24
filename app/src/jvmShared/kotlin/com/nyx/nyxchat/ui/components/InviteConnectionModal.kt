package com.nyx.nyxchat.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.chat.ComposerKeyboard
import com.nyx.nyxchat.ui.platform.isolateBidi
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import dev.chrisbanes.haze.HazeState
import java.util.UUID

/**
 * Invite Connection Modal
 */
@Composable
fun InviteConnectionModal(
    contactName: String,
    isLoading: Boolean,
    @StringRes error: Int?,
    onContactNameChange: (String) -> Unit,
    onCancel: () -> Unit,
    onInvite: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    errorAttempts: Int? = null,
) {
    // No chat exists yet, so the colour comes from an id made for this sheet alone
    val avatarSeed = remember { UUID.randomUUID().toString() }
    val keyboardController = LocalSoftwareKeyboardController.current

    BottomSheetModal(
        title = "", // No title in BottomSheetModal header for this design
        onDismiss = onCancel,
        modifier = modifier,
        hazeState = hazeState,
        scrollable = false,
    ) {
        FloatingSheetActions(
            modifier = Modifier.weight(1f, fill = false),
            buttons = {
                GlassButton(
                    text = stringResource(R.string.invite_modal_invite),
                    onClick = onInvite,
                    enabled = !isLoading && contactName.isNotBlank(),
                    fillMaxWidth = true,
                    size = ButtonSize.Medium,
                    fitOneLine = true,
                )
                FlatButton(
                    text = stringResource(R.string.invite_modal_cancel),
                    onClick = onCancel,
                    fillMaxWidth = true,
                    size = ButtonSize.Medium,
                    fitOneLine = true,
                )
            },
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

                NoPersonalizedLearning {
                    GlassTextField(
                        value = contactName,
                        onValueChange = onContactNameChange,
                        label = stringResource(R.string.invite_contact_name_placeholder),
                        modifier = Modifier.liftedOverButton(),
                        singleLine = true,
                        keyboardOptions = ComposerKeyboard.nameKeyboardOptions(),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                keyboardController?.hide()
                                if (contactName.isNotBlank()) {
                                    onInvite()
                                }
                            },
                        ),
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
                    text = stringResource(R.string.invite_modal_title, isolateBidi(contactName)),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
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
                    text = stringResource(R.string.invite_modal_description),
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
                        // Only the attempt-count message carries a format argument.
                        text = errorAttempts?.let { stringResource(errorRes, it) }
                            ?: stringResource(errorRes),
                        fontFamily = Inter,
                        fontWeight = FontWeight.Normal,
                        fontSize = 14.sp,
                        color = NyxTheme.colors.errorText,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(top = Dimensions.textGap - Dimensions.textGapTight),
                    )
                }
            }
        }
    }
}
