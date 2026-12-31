package com.nyx.nyxchat.ui.welcome

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.backup.RestoreMode
import com.nyx.nyxchat.domain.backup.RestoreNotice
import com.nyx.nyxchat.ui.backup.messageRes
import com.nyx.nyxchat.ui.components.BottomActionBar
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.InfoModal
import com.nyx.nyxchat.ui.components.TermsPrivacyLink
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeText
import com.nyx.nyxchat.ui.inapp.NoticeTone
import com.nyx.nyxchat.ui.inapp.NyxNotice
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import com.nyx.nyxchat.ui.welcome.components.LanguageSelectionModal
import com.nyx.nyxchat.ui.welcome.components.SecurityFeatureCarousel

@Composable
fun WelcomeScreen(
    navigationHandler: NavigationHandler,
    modifier: Modifier = Modifier,
    viewModel: WelcomeViewModel = hiltViewModel(),
    restoreViewModel: WelcomeRestoreViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val restoreState by restoreViewModel.uiState.collectAsStateWithLifecycle()
    val restoreNotice by restoreViewModel.notice.collectAsStateWithLifecycle()

    // `stringResource` needs a Composable scope; the clickable's label parameter
    // is evaluated inside the layout lambda below, so resolve it up here.
    val changeLanguageLabel = stringResource(R.string.content_desc_change_language)

    // Handle navigation when ViewModel triggers it
    LaunchedEffect(uiState.shouldNavigateToSetup, uiState.navigationDestination) {
        val destination = uiState.navigationDestination
        if (uiState.shouldNavigateToSetup && destination != null) {
            navigationHandler.navigate(destination)
            viewModel.onNavigationHandled()
        }
    }

    // The restore choice ends in the PIN setup (or the login of a device that is set up already).
    LaunchedEffect(restoreViewModel) {
        restoreViewModel.destinations.collect { destination -> navigationHandler.navigate(destination) }
    }

    RestoreNoticeEffect(restoreNotice, restoreViewModel::onNoticeDismissed)

    WelcomeContent(
        currentLanguageCode = uiState.currentLanguage?.code?.uppercase() ?: "EN",
        changeLanguageLabel = changeLanguageLabel,
        isLoading = uiState.isLoading,
        onLanguageClick = viewModel::onLanguageButtonClicked,
        onRestoreClick = restoreViewModel::onRestoreOrTransferClicked,
        onSetupClick = viewModel::onSetupClicked,
        linkOnly = restoreViewModel.linkOnly,
        onLinkClick = { restoreViewModel.onModeChosen(RestoreMode.LinkDevice) },
        modifier = modifier,
    )

    // Transfer from the old phone, or restore from a backup file
    InfoModal(
        isVisible = restoreState.showChoice,
        title = stringResource(R.string.welcome_restore_choice_title),
        message = stringResource(R.string.welcome_restore_choice_message),
        primaryButtonText = stringResource(R.string.welcome_restore_choice_transfer),
        secondaryButtonText = stringResource(R.string.welcome_restore_choice_file),
        onPrimaryClick = { restoreViewModel.onModeChosen(RestoreMode.FromTransfer) },
        onSecondaryClick = { restoreViewModel.onModeChosen(RestoreMode.FromFile) },
        tertiaryButtonText = stringResource(R.string.welcome_restore_choice_linked),
        onTertiaryClick = { restoreViewModel.onModeChosen(RestoreMode.LinkDevice) },
        onDismiss = restoreViewModel::onChoiceDismissed,
    )

    // Language selection modal
    if (uiState.showLanguageModal) {
        LanguageSelectionModal(
            languages = uiState.availableLanguages,
            onLanguageSelected = viewModel::onLanguageSelected,
            onDismiss = viewModel::onLanguageModalDismissed,
        )
    }
}

/** The Welcome page without its view models: the header, the carousel and the buttons. */
@Composable
internal fun WelcomeContent(
    currentLanguageCode: String,
    changeLanguageLabel: String,
    isLoading: Boolean,
    onLanguageClick: () -> Unit,
    onRestoreClick: () -> Unit,
    onSetupClick: () -> Unit,
    modifier: Modifier = Modifier,
    linkOnly: Boolean = false,
    onLinkClick: () -> Unit = {},
) {
    BoxWithConstraints(
        modifier =
        modifier
            .fillMaxSize()
            .background(NyxTheme.colors.background),
        contentAlignment = Alignment.TopCenter,
    ) {
        // The carousel grows into the room the spacer below it would leave empty: the two together
        // are the room it has, which stays the same as it trades height with the spacer
        val density = LocalDensity.current
        var carouselHeight by remember { mutableIntStateOf(0) }
        var freeHeight by remember { mutableIntStateOf(0) }

        // The column fills the screen and scrolls when it is taller than a sideways phone;
        // heightIn(min) plus the spacer between the sections keeps the buttons at the bottom
        // while the top section keeps its natural height
        Column(
            modifier = Modifier
                .widthIn(max = Dimensions.contentMaxWidth)
                .fillMaxWidth()
                .heightIn(min = maxHeight)
                .verticalScroll(rememberScrollState()),
        ) {
            // Top section with logo and text
            Column(
                modifier =
                Modifier.fillMaxWidth(),
            ) {
                Spacer(modifier = Modifier.statusBarsPadding().height(16.dp))

                // Content padding
                Column(
                    modifier = Modifier.padding(horizontal = 40.dp),
                ) {
                    // Header with logo and language selector
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Logo and Nyx text header
                        Row(
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(12.5.dp),
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.logo),
                                // Decorative: the "Nyx" wordmark beside it already says the name.
                                contentDescription = null,
                                modifier = Modifier.size(50.dp),
                                colorFilter = ColorFilter.tint(NyxTheme.colors.content),
                            )
                            Text(
                                text = stringResource(R.string.app_name),
                                fontFamily = BricolageGrotesque,
                                fontSize = 35.sp,
                                color = NyxTheme.colors.content,
                                fontWeight = FontWeight.Normal,
                            )
                        }

                        // Language selector button
                        Row(
                            modifier = Modifier
                                .clickable(
                                    onClickLabel = changeLanguageLabel,
                                    role = Role.Button,
                                ) { onLanguageClick() }
                                // `clickable` is chained first so the touch bounds cover the padded
                                // node. minHeight only: the header row is already 50dp tall from the
                                // logo, so reserving 48dp here costs no pixels, while a minWidth
                                // would nudge the content left inside the SpaceBetween row.
                                .defaultMinSize(minHeight = Dimensions.minTouchTarget)
                                .semantics(mergeDescendants = true) {},
                            horizontalArrangement = Arrangement.spacedBy(4.dp), // gap-1
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = currentLanguageCode,
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Default, // Inter:Regular
                                fontSize = 16.sp, // text-[16px]
                                color = NyxTheme.colors.contentSecondary, // text-[rgba(255,255,255,0.75)]
                                fontWeight = FontWeight.Normal,
                            )
                            NyxIcon(
                                glyph = NyxIcons.ChevronDown,
                                // The row owns the button semantics; the "EN" beside it is the label.
                                contentDescription = null,
                                modifier = Modifier.size(20.dp), // size-5 = 20dp
                                tint = NyxTheme.colors.contentSecondary,
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(28.dp))

                    // Text content
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(Dimensions.textGapTight),
                    ) {
                        // Main heading
                        Text(
                            text = stringResource(R.string.welcome_chat_better),
                            fontFamily = BricolageGrotesque,
                            fontSize = 48.sp, // text-[48px]
                            color = NyxTheme.colors.content,
                            letterSpacing = tracked((-2.4).sp), // tracking-[-2.4px]
                            lineHeight = 56.sp, // Proper line spacing for multi-line headers
                            fontWeight = FontWeight.Normal,
                        )

                        // Subtitle
                        Text(
                            text = stringResource(R.string.welcome_subtitle),
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Default, // Inter:Regular
                            fontSize = 16.sp, // text-[16px]
                            color = NyxTheme.colors.contentSecondary, // text-[rgba(255,255,255,0.75)]
                            fontWeight = FontWeight.Normal,
                        )
                    }

                    // Security feature carousel (animated showcase)
                    Spacer(modifier = Modifier.height(16.dp))
                    SecurityFeatureCarousel(
                        room = with(density) { (carouselHeight + freeHeight).toDp() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .onSizeChanged { carouselHeight = it.height },
                    )
                }
            }

            // An empty spacer may collapse to nothing; the top section never does
            Spacer(modifier = Modifier.weight(1f).onSizeChanged { freeHeight = it.height })

            // Bottom section with buttons
            BottomActionBar {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        if (linkOnly) {
                            GlassButton(
                                text = stringResource(R.string.welcome_link_account),
                                onClick = onLinkClick,
                                fillMaxWidth = true,
                                enabled = !isLoading,
                                size = ButtonSize.Large,
                            )
                        } else {
                            GlassButton(
                                text = stringResource(R.string.welcome_set_up),
                                onClick = onSetupClick,
                                fillMaxWidth = true,
                                enabled = !isLoading,
                                size = ButtonSize.Large,
                            )
                            FlatButton(
                                text = stringResource(R.string.welcome_restore),
                                onClick = onRestoreClick,
                                fillMaxWidth = true,
                                size = ButtonSize.Large,
                            )
                        }
                    }
                    TermsPrivacyLink()
                }
            }
        }
    }
}

/** Says why the last restore did not finish, or that this phone is erased, until it is put away. */
@Composable
internal fun RestoreNoticeEffect(restoreNotice: RestoreNotice?, onDismiss: () -> Unit) {
    val notifier = LocalInAppNotifier.current
    DisposableEffect(restoreNotice, notifier) {
        val notice = restoreNotice?.let { NyxNotice(NoticeTone.Error, NoticeText(it.messageRes()), onDismiss = onDismiss) }
        notice?.let(notifier::show)
        onDispose { notice?.let(notifier::withdraw) }
    }
}

/** The text a failed restore left for Welcome. */
internal fun RestoreNotice.messageRes(): Int = when (this) {
    is RestoreNotice.Backup -> failure.messageRes()
    is RestoreNotice.Transfer -> failure.messageRes()
    RestoreNotice.PhoneErased -> R.string.transfer_send_done_title
    RestoreNotice.LinkUnfinished -> R.string.link_join_unfinished
    RestoreNotice.LinkNoSpace -> R.string.backup_error_no_space
}

// Multi-locale preview annotations for localization testing
@Preview(locale = "en", name = "English")
@Preview(locale = "en-rXA", name = "English - Pseudo (Accented)")
@Preview(locale = "ar-rXB", name = "Arabic - Pseudo (RTL)")
@Preview(locale = "es", name = "Spanish")
@Preview(locale = "fr", name = "French")
@Preview(locale = "de", name = "German - Long text")
annotation class LocalePreviews

@LocalePreviews
@Composable
fun WelcomeScreenPreview() {
    MyApplicationTheme {
        // Static preview content since WelcomeScreen requires NavigationHandler
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(NyxTheme.colors.background),
        ) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 40.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "Welcome to Nyx",
                    color = NyxTheme.colors.content,
                    fontSize = 48.sp,
                    fontWeight = FontWeight.Normal,
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "Private, secure messaging with complete control over your data",
                    color = NyxTheme.colors.contentSecondary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                )
            }
        }
    }
}
