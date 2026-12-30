package com.nyx.nyxchat.ui.contactinfo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.control.ContactSecurity
import com.nyx.nyxchat.ui.chat.ComposerKeyboard
import com.nyx.nyxchat.ui.components.AvatarImage
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.components.GrayTone
import com.nyx.nyxchat.ui.components.LocalModalLook
import com.nyx.nyxchat.ui.components.NoPersonalizedLearning
import com.nyx.nyxchat.ui.components.WindowActions
import com.nyx.nyxchat.ui.components.grayFill
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.shareText
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import com.nyx.nyxchat.utils.rememberPlatformContext
import dev.chrisbanes.haze.HazeState

/**
 * The contact sheet of the direct chat [conversationId]: the contact's name, a small mark when the
 * chat is verified, and an Advanced section with the security code and the verification link.
 * Nothing here asks the user to verify: an unverified chat shows no mark and no warning.
 */
@Composable
fun ContactInfoSheet(
    conversationId: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    val viewModel = hiltViewModel<ContactInfoViewModel, ContactInfoViewModel.Factory>(
        key = conversationId,
        creationCallback = { factory -> factory.create(conversationId) },
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // The view model outlives the sheet, so each opening reads the chat again
    LaunchedEffect(viewModel) { viewModel.onOpened() }
    ContactInfoContent(
        state = state,
        conversationId = conversationId,
        onAdvancedToggled = viewModel::onAdvancedToggled,
        onDigitsMatch = viewModel::onDigitsMatch,
        onClearVerification = viewModel::onClearVerificationClicked,
        onEditNickname = viewModel::onEditNicknameClicked,
        onNicknameDraftChange = viewModel::onNicknameDraftChanged,
        onNicknameSave = viewModel::onNicknameSaved,
        onNicknameCancel = viewModel::onNicknameEditCancelled,
        onNicknameClear = viewModel::onNicknameCleared,
        onShowMyPictureChange = viewModel::onShowMyPictureChanged,
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
    )
}

/** The sheet of [ContactInfoSheet] over a given [state], so a test can drive it without a view model. */
@Composable
internal fun ContactInfoContent(
    state: ContactInfoUiState,
    conversationId: String,
    onAdvancedToggled: () -> Unit,
    onDigitsMatch: () -> Unit,
    onClearVerification: () -> Unit,
    onEditNickname: () -> Unit,
    onNicknameDraftChange: (String) -> Unit,
    onNicknameSave: () -> Unit,
    onNicknameCancel: () -> Unit,
    onNicknameClear: () -> Unit,
    onShowMyPictureChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    val security = state.security
    val isWindow = LocalModalLook.current.isWindow
    BottomSheetModal(
        // A window's panel is titled by what it is, and names the contact under the picture
        title = if (isWindow) stringResource(R.string.chat_menu_action_contact_info) else security?.contactName.orEmpty(),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
        scrollable = true,
    ) {
        if (security == null) return@BottomSheetModal
        AvatarImage(
            name = security.contactName,
            seed = conversationId,
            avatar = security.picture,
            size = if (isWindow) WINDOW_AVATAR else Dimensions.avatarSizeChatHeader,
            cornerRadius = if (isWindow) WINDOW_AVATAR / 2 else Dimensions.avatarCornerRadiusChatHeader,
            contentDescription = null,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
        if (isWindow) {
            Column(Modifier.fillMaxWidth().padding(top = Dimensions.paragraphGap), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = security.contactName,
                    style = MaterialTheme.typography.titleLarge.tracked(),
                    color = NyxTheme.colors.content,
                    textAlign = TextAlign.Center,
                )
                if (security.verified) VerifiedMark()
            }
        }
        Column(
            if (isWindow) {
                Modifier
                    .padding(vertical = Dimensions.spacingMedium)
                    .grayFill(RoundedCornerShape(Dimensions.cornerRadiusXLarge), GrayTone.Muted)
                    .padding(Dimensions.spacingSmall)
            } else {
                Modifier
            },
        ) {
            NicknameRow(
                security = security,
                isEditing = state.isEditingNickname,
                draft = state.nicknameDraft,
                enabled = !state.isWriting,
                onEdit = onEditNickname,
                onDraftChange = onNicknameDraftChange,
                onSave = onNicknameSave,
                onCancel = onNicknameCancel,
                onClear = onNicknameClear,
            )
            if (state.hasOwnPicture) {
                ShowMyPictureRow(checked = security.showMyPicture, enabled = !state.isWriting, onCheckedChange = onShowMyPictureChange)
            }
        }
        if (security.verified && !isWindow) VerifiedMark()
        AdvancedHeader(open = state.advancedOpen, onToggled = onAdvancedToggled)
        if (state.advancedOpen) {
            AdvancedBody(
                security = security,
                isWriting = state.isWriting,
                canVerify = state.canVerify,
                onDigitsMatch = onDigitsMatch,
                onClearVerification = onClearVerification,
            )
        }
        if (isWindow) {
            WindowActions(Modifier.padding(start = 8.dp, top = 20.dp, end = 8.dp)) {
                GlassButton(text = stringResource(R.string.editor_done), onClick = onDismiss, size = ButtonSize.Window, icon = null)
            }
        }
    }
}

@Composable
private fun NicknameRow(
    security: ContactSecurity,
    isEditing: Boolean,
    draft: String,
    enabled: Boolean,
    onEdit: () -> Unit,
    onDraftChange: (String) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    onClear: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    LaunchedEffect(isEditing) {
        if (isEditing) focusRequester.requestFocus()
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isEditing) {
            Box(modifier = Modifier.weight(1f)) {
                NoPersonalizedLearning {
                    GlassTextField(
                        value = draft,
                        onValueChange = onDraftChange,
                        label = stringResource(R.string.contact_info_nickname_hint),
                        description = stringResource(R.string.contact_info_nickname_label),
                        fieldModifier = Modifier.focusRequester(focusRequester),
                        enabled = enabled,
                        singleLine = true,
                        keyboardOptions = ComposerKeyboard.nameKeyboardOptions(),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                keyboardController?.hide()
                                onSave()
                            },
                        ),
                    )
                }
            }
            IconButton(onClick = onCancel) {
                NyxIcon(glyph = NyxIcons.X, contentDescription = stringResource(R.string.settings_profile_cancel), tint = NyxTheme.colors.contentSecondary)
            }
            IconButton(onClick = onSave, enabled = enabled) {
                NyxIcon(glyph = NyxIcons.Check, contentDescription = stringResource(R.string.settings_profile_save), tint = NyxTheme.colors.content)
            }
        } else {
            if (security.nickname == null) {
                if (LocalModalLook.current.isWindow) NicknameCaption(Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
            } else {
                Text(
                    text = stringResource(R.string.contact_info_their_name, security.theirName),
                    style = MaterialTheme.typography.bodyMedium,
                    color = NyxTheme.colors.contentSecondary,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onClear, enabled = enabled) {
                    NyxIcon(glyph = NyxIcons.X, contentDescription = stringResource(R.string.contact_info_nickname_clear), tint = NyxTheme.colors.contentSecondary)
                }
            }
            IconButton(onClick = onEdit, enabled = enabled) {
                NyxIcon(glyph = NyxIcons.Pencil, contentDescription = stringResource(R.string.contact_info_nickname_label), tint = NyxTheme.colors.contentSecondary)
            }
        }
    }
}

/** What the pencil is for, where no nickname is set yet. */
@Composable
private fun NicknameCaption(modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(text = stringResource(R.string.contact_info_nickname_label), style = MaterialTheme.typography.bodyMedium, color = NyxTheme.colors.content)
        Text(text = stringResource(R.string.contact_info_nickname_hint), style = MaterialTheme.typography.bodySmall, color = NyxTheme.colors.contentSecondary)
    }
}

@Composable
private fun VerifiedMark() {
    Row(
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NyxIcon(
            glyph = NyxIcons.RosetteDiscountCheck,
            // The words beside the glyph say it
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = NyxTheme.colors.contentSecondary,
        )
        Text(
            text = stringResource(R.string.contact_info_verified),
            style = MaterialTheme.typography.bodyMedium,
            color = NyxTheme.colors.contentSecondary,
        )
    }
}

/** The switch that shows or hides our profile picture for this contact. */
@Composable
private fun ShowMyPictureRow(checked: Boolean, enabled: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val label = stringResource(R.string.contact_info_show_my_picture)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 8.dp, vertical = Dimensions.textGap),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = NyxTheme.colors.content,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun AdvancedHeader(open: Boolean, onToggled: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .sizeIn(minHeight = Dimensions.minTouchTarget)
            .toggleable(value = open, role = Role.Button, onValueChange = { onToggled() })
            .padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.contact_info_advanced),
            fontFamily = Inter,
            fontSize = 16.sp,
            fontWeight = FontWeight.Normal,
            color = NyxTheme.colors.content,
        )
        NyxIcon(
            glyph = if (open) NyxIcons.ChevronUp else NyxIcons.ChevronDown,
            contentDescription = null,
            tint = NyxTheme.colors.content,
        )
    }
}

@Composable
private fun AdvancedBody(
    security: ContactSecurity,
    isWriting: Boolean,
    canVerify: Boolean,
    onDigitsMatch: () -> Unit,
    onClearVerification: () -> Unit,
) {
    val context = rememberPlatformContext()
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        Text(
            text = stringResource(R.string.contact_info_security_code),
            style = MaterialTheme.typography.bodyMedium,
            color = NyxTheme.colors.content,
        )
        Spacer(Modifier.height(Dimensions.textGap))
        DigitGrid(security.digitGroups)
        Spacer(Modifier.height(Dimensions.paragraphGap))
        Text(
            text = stringResource(R.string.contact_info_security_code_hint, security.contactName),
            style = MaterialTheme.typography.bodySmall,
            color = NyxTheme.colors.contentSecondary,
        )
        Spacer(Modifier.height(Dimensions.paragraphGap))
        Text(
            text = stringResource(R.string.contact_info_send_link_hint),
            style = MaterialTheme.typography.bodySmall,
            color = NyxTheme.colors.contentSecondary,
        )
        Spacer(Modifier.height(Dimensions.sectionGap))
        Column(verticalArrangement = Arrangement.spacedBy(Dimensions.buttonGap)) {
            if (canVerify) {
                if (security.verified) {
                    FlatButton(
                        text = stringResource(R.string.contact_info_clear_verification),
                        onClick = onClearVerification,
                        size = ButtonSize.Medium,
                        fillMaxWidth = true,
                        enabled = !isWriting,
                        fitOneLine = true,
                    )
                } else {
                    GlassButton(
                        text = stringResource(R.string.contact_info_they_match),
                        onClick = onDigitsMatch,
                        size = ButtonSize.Medium,
                        fillMaxWidth = true,
                        enabled = !isWriting,
                        icon = null,
                        fitOneLine = true,
                    )
                }
            }
            FlatButton(
                text = stringResource(R.string.contact_info_send_link),
                onClick = {
                    shareText(context, context.getString(R.string.contact_info_link_share_text, security.link))
                },
                size = ButtonSize.Medium,
                fillMaxWidth = true,
                enabled = !isWriting,
                fitOneLine = true,
            )
        }
    }
}

/** The twelve groups of five digits, three rows of four, in a face where every digit is as wide as the next. */
@Composable
private fun DigitGrid(groups: List<String>) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        groups.chunked(GROUPS_PER_ROW).forEach { row ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                row.forEach { group ->
                    Text(
                        text = group,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 16.sp,
                        color = NyxTheme.colors.content,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

private const val GROUPS_PER_ROW = 4
private val WINDOW_AVATAR = 96.dp
