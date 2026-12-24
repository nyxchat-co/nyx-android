package com.nyx.nyxchat.ui.aboutyou

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.ui.chat.ComposerKeyboard
import com.nyx.nyxchat.ui.components.AvatarGradient
import com.nyx.nyxchat.ui.components.AvatarImage
import com.nyx.nyxchat.ui.components.AvatarTile
import com.nyx.nyxchat.ui.components.FloatingBottomAction
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.components.InfoModal
import com.nyx.nyxchat.ui.components.NoPersonalizedLearning
import com.nyx.nyxchat.ui.components.NoScreenLockCard
import com.nyx.nyxchat.ui.components.ScrollingScreenColumn
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.platform.rememberImagePicker
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked

@Composable
fun AboutYouScreen(
    navigationHandler: NavigationHandler,
    modifier: Modifier = Modifier,
    viewModel: AboutYouViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var displayName by rememberSaveable { mutableStateOf("") }

    val pickPicture = rememberImagePicker(viewModel::onPictureChosen)
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                AboutYouEvent.PickPicture -> pickPicture()
            }
        }
    }

    // Navigate when setup is complete
    LaunchedEffect(uiState.isSaveSuccess) {
        if (uiState.isSaveSuccess) {
            navigationHandler.navigateAndClearStack(uiState.nextRoute)
        }
    }

    // Prevent back navigation during setup flow
    BackHandler(enabled = true) {
        // Do nothing - prevent going back
    }

    AboutYouContent(
        displayName = displayName,
        showNoScreenLockWarning = uiState.showNoScreenLockWarning,
        pictureUri = uiState.pictureUri,
        onChangePicture = viewModel::onChangePictureClicked,
        onDisplayNameChange = { displayName = it },
        onNext = {
            viewModel.updateDisplayName(displayName)
            viewModel.saveUserInfo()
        },
        modifier = modifier,
    )

    InfoModal(
        isVisible = uiState.showPictureNotice,
        title = stringResource(R.string.settings_profile_picture_notice_title),
        message = stringResource(R.string.settings_profile_picture_notice_body),
        primaryButtonText = stringResource(R.string.settings_profile_change_picture),
        secondaryButtonText = stringResource(R.string.button_cancel),
        onPrimaryClick = viewModel::onPictureNoticeConfirmed,
        onSecondaryClick = viewModel::onPictureNoticeDismissed,
        onDismiss = viewModel::onPictureNoticeDismissed,
    )
}

/** The name page without its view model: the title and subtitle scroll with the field, so a short window keeps the field in reach. */
@Composable
internal fun AboutYouContent(
    displayName: String,
    onDisplayNameChange: (String) -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    showNoScreenLockWarning: Boolean = false,
    pictureUri: String? = null,
    onChangePicture: () -> Unit = {},
) {
    FloatingBottomAction(
        modifier = modifier.background(NyxTheme.colors.background),
        button = { buttonModifier ->
            GlassButton(
                text = stringResource(R.string.about_you_next),
                onClick = onNext,
                modifier = buttonModifier,
                enabled = displayName.trim().isNotEmpty(),
                fillMaxWidth = true,
                icon = null,
                size = ButtonSize.Large,
            )
        },
    ) {
        ScrollingScreenColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = Dimensions.bottomActionHorizontal),
        ) {
            Column(
                modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(top = 20.dp, bottom = 40.dp),
            ) {
                Text(
                    text = stringResource(R.string.about_you_title),
                    fontFamily = BricolageGrotesque,
                    fontSize = 36.sp,
                    fontWeight = FontWeight.Normal,
                    color = NyxTheme.colors.content,
                    lineHeight = 40.sp,
                    letterSpacing = tracked((-1.8).sp),
                )
                Spacer(modifier = Modifier.height(Dimensions.textGapTight))
                Text(
                    text = stringResource(R.string.about_you_subtitle),
                    fontFamily = Inter,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                    color = NyxTheme.colors.contentSecondary,
                    lineHeight = 20.sp,
                    letterSpacing = 0.sp,
                )
            }

            // The optional profile picture: a silhouette until one is picked; tapping the tile picks one
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                val pickLabel = stringResource(if (pictureUri == null) R.string.about_you_add_picture else R.string.settings_profile_change_picture)
                val tile = Modifier
                    .clip(RoundedCornerShape(Dimensions.avatarCornerRadiusListItem))
                    .clickable(onClickLabel = pickLabel, role = Role.Button, onClick = onChangePicture)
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
                        name = displayName,
                        seed = AvatarGradient.OWN_SEED,
                        imageUrl = pictureUri,
                        size = Dimensions.avatarSizeLarge,
                        cornerRadius = Dimensions.avatarCornerRadiusListItem,
                        contentDescription = stringResource(R.string.settings_profile_avatar_description),
                        modifier = tile,
                    )
                }
            }

            // Display Name Input Field
            NoPersonalizedLearning {
                GlassTextField(
                    modifier = Modifier.liftedOverButton(),
                    value = displayName,
                    onValueChange = {
                        if (it.length <= AppConstants.Validation.MAX_DISPLAY_NAME_LENGTH) onDisplayNameChange(it)
                    },
                    label = stringResource(R.string.display_name_placeholder),
                    singleLine = true,
                    keyboardOptions = ComposerKeyboard.nameKeyboardOptions(),
                )
            }

            // A warning, not a gate: Next stays as it is
            if (showNoScreenLockWarning) {
                NoScreenLockCard(modifier = Modifier.padding(top = Dimensions.sectionGap))
            }
            Spacer(modifier = Modifier.height(buttonHeight))
        }
    }
}
