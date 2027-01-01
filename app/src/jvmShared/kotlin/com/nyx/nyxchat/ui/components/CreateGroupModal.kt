package com.nyx.nyxchat.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.chat.ComposerKeyboard
import com.nyx.nyxchat.ui.groupmembers.NewGroupViewModel
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.rememberImagePicker
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import dev.chrisbanes.haze.HazeState
import java.util.UUID

/**
 * Create Group Modal - for creating a new group chat
 *
 * Similar to InviteConnectionModal but for group creation.
 * Uses green avatar color to differentiate from person invites.
 *
 * A desktop window also picks who to invite ([CreateGroupWindowContent]) and offers no picture: the group is made by the main
 * device, the request has no field for one, and one set here before anybody joins would not reach it.
 */
@Composable
fun CreateGroupModal(
    groupName: String,
    profileInitials: String,
    pictureUri: String?,
    isLoading: Boolean,
    @StringRes error: Int?,
    onGroupNameChange: (String) -> Unit,
    onPictureChosen: (String) -> Unit,
    onCancel: () -> Unit,
    onCreate: (members: List<String>) -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    sameMembersAs: String? = null,
) {
    val pickPicture = rememberImagePicker { uri -> uri?.let(onPictureChosen) }
    BottomSheetModal(
        title = "",
        onDismiss = onCancel,
        modifier = modifier,
        hazeState = hazeState,
        scrollable = false,
        windowWidth = 440.dp,
    ) {
        if (LocalModalLook.current.isWindow) {
            val viewModel = hiltViewModel<NewGroupViewModel>()
            val candidates by viewModel.candidates.collectAsStateWithLifecycle(null)
            val sameMembers by remember(sameMembersAs) { viewModel.chatsWithMembersOf(sameMembersAs) }.collectAsStateWithLifecycle(emptySet())
            CreateGroupWindowContent(
                groupName = groupName,
                candidates = candidates,
                invitesOffered = remember { viewModel.invitesOffered },
                isLoading = isLoading,
                error = error,
                onGroupNameChange = onGroupNameChange,
                onCancel = onCancel,
                onCreate = onCreate,
                startsWith = if (sameMembersAs == null) null else sameMembers,
            )
        } else {
            CreateGroupModalContent(
                groupName = groupName,
                profileInitials = profileInitials,
                pictureUri = pictureUri,
                isLoading = isLoading,
                error = error,
                onGroupNameChange = onGroupNameChange,
                onPickPicture = pickPicture,
                onCancel = onCancel,
                onCreate = { onCreate(emptyList()) },
            )
        }
    }
}

/**
 * The sheet of [CreateGroupModal] without the dialog window: the testable half. The keyboard's
 * Done creates the group as the Create button does, and only when the button would: a name is
 * there and no create is running.
 */
@Composable
internal fun ColumnScope.CreateGroupModalContent(
    groupName: String,
    profileInitials: String,
    pictureUri: String?,
    isLoading: Boolean,
    @StringRes error: Int?,
    onGroupNameChange: (String) -> Unit,
    onPickPicture: () -> Unit,
    onCancel: () -> Unit,
    onCreate: () -> Unit,
) {
    // No chat exists yet, so the colour comes from an id made for this sheet alone
    val avatarSeed = remember { UUID.randomUUID().toString() }
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    // With the keyboard up the sheet is short: the top scrolls under the buttons, which float
    FloatingSheetActions(
        modifier = Modifier.weight(1f, fill = false),
        buttons = {
            GlassButton(
                text = stringResource(R.string.create_group_create),
                onClick = onCreate,
                enabled = !isLoading && groupName.isNotBlank(),
                fillMaxWidth = true,
                size = ButtonSize.Medium,
                fitOneLine = true,
            )
            FlatButton(
                text = stringResource(R.string.create_group_cancel),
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
            val pickLabel = stringResource(if (pictureUri == null) R.string.about_you_add_picture else R.string.settings_profile_change_picture)
            val tile = Modifier
                .clip(RoundedCornerShape(Dimensions.avatarCornerRadiusListItem))
                .clickable(onClickLabel = pickLabel, role = Role.Button, onClick = onPickPicture)
            if (pictureUri == null) {
                AvatarTile(size = Dimensions.avatarSizeLarge, cornerRadius = Dimensions.avatarCornerRadiusListItem, modifier = tile) {
                    NyxIcon(
                        glyph = NyxIcons.MaskFilled,
                        contentDescription = pickLabel,
                        modifier = Modifier.size(Dimensions.avatarSizeLarge * 0.72f),
                        tint = NyxTheme.colors.onContent,
                    )
                }
            } else {
                AvatarImage(
                    name = groupName.ifBlank { profileInitials },
                    seed = avatarSeed,
                    imageUrl = pictureUri,
                    size = Dimensions.avatarSizeLarge,
                    cornerRadius = Dimensions.avatarCornerRadiusListItem,
                    modifier = tile,
                )
            }

            NoPersonalizedLearning {
                GlassTextField(
                    value = groupName,
                    onValueChange = onGroupNameChange,
                    label = stringResource(R.string.create_group_name_placeholder),
                    modifier = Modifier.liftedOverButton(),
                    fieldModifier = Modifier.focusRequester(focusRequester),
                    singleLine = true,
                    keyboardOptions = ComposerKeyboard.nameKeyboardOptions(),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            keyboardController?.hide()
                            if (!isLoading && groupName.isNotBlank()) {
                                onCreate()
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
                text = stringResource(R.string.create_group_title),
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
                text = stringResource(R.string.create_group_subtitle),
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
    }

    // Auto-focus the text field when modal opens
    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }
}
