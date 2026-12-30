package com.nyx.nyxchat.ui.setup

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.backup.RestoreMode
import com.nyx.nyxchat.domain.model.Language
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.glassBlur
import com.nyx.nyxchat.ui.components.openTermsPage
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.utils.rememberPlatformContext
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import com.nyx.nyxchat.ui.welcome.RestoreNoticeEffect
import com.nyx.nyxchat.ui.welcome.WelcomeRestoreViewModel
import com.nyx.nyxchat.ui.welcome.WelcomeViewModel
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

private val MenuShape = RoundedCornerShape(16.dp)
private const val MENU_SCRIM_ALPHA = 0.25f
private const val PICKED_ALPHA = 0.08f

/** The first window of a new install on a computer, which only links to an account a phone made. */
@Composable
fun WelcomeWindow(
    navigationHandler: NavigationHandler,
    viewModel: WelcomeViewModel = hiltViewModel(),
    restoreViewModel: WelcomeRestoreViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val notice by restoreViewModel.notice.collectAsStateWithLifecycle()
    val context = rememberPlatformContext()
    val notifier = LocalInAppNotifier.current

    LaunchedEffect(restoreViewModel) {
        restoreViewModel.destinations.collect { destination -> navigationHandler.navigate(destination) }
    }
    RestoreNoticeEffect(notice, restoreViewModel::onNoticeDismissed)

    WelcomeWindowContent(
        languages = state.availableLanguages,
        language = state.currentLanguage?.displayName.orEmpty(),
        menuOpen = state.showLanguageModal,
        onLinkClick = { restoreViewModel.onModeChosen(RestoreMode.LinkDevice) },
        onTermsClick = { openTermsPage(context, notifier) },
        onMenuOpen = viewModel::onLanguageButtonClicked,
        onMenuDismiss = viewModel::onLanguageModalDismissed,
        onLanguagePicked = viewModel::onLanguageSelected,
    )
}

@Composable
fun WelcomeWindowContent(
    languages: List<Language>,
    language: String,
    menuOpen: Boolean,
    onLinkClick: () -> Unit,
    onTermsClick: () -> Unit,
    onMenuOpen: () -> Unit,
    onMenuDismiss: () -> Unit,
    onLanguagePicked: (String) -> Unit,
) {
    val haze = rememberHazeState()
    val changeLanguage = stringResource(R.string.content_desc_change_language)
    Box(Modifier.fillMaxSize()) {
        SetupFrame(
            modifier = (if (menuOpen) Modifier.hazeSource(haze).clearAndSetSemantics {} else Modifier),
            footer = {
                SetupTextButton(language, onMenuOpen, trailing = NyxIcons.ChevronDown, onClickLabel = changeLanguage)
                SetupTextButton(stringResource(R.string.welcome_terms_privacy), onTermsClick)
            },
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(28.dp)) {
                Image(
                    painter = painterResource(R.drawable.logo),
                    contentDescription = null,
                    modifier = Modifier.size(72.dp),
                    colorFilter = ColorFilter.tint(NyxTheme.colors.content),
                )
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.welcome_chat_better),
                        style = MaterialTheme.typography.displayLarge.copy(fontSize = 44.sp, lineHeight = 46.sp, letterSpacing = tracked((-2.2).sp)),
                        color = NyxTheme.colors.content,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = stringResource(R.string.welcome_subtitle),
                        style = SetupBody,
                        color = NyxTheme.colors.contentSecondary,
                        textAlign = TextAlign.Center,
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    GlassButton(text = stringResource(R.string.welcome_link_account), onClick = onLinkClick, size = ButtonSize.Window, icon = null)
                    Text(
                        text = stringResource(R.string.desktop_setup_need_phone),
                        style = SetupCaption,
                        color = NyxTheme.colors.contentHint,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        if (menuOpen) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            Box(
                Modifier
                    .fillMaxSize()
                    .glassBlur(haze)
                    .background(NyxTheme.colors.scrim.copy(alpha = MENU_SCRIM_ALPHA))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onMenuDismiss),
            )
            // The button the menu belongs to stays sharp under it, in its own place
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = SetupGutter, top = LocalSetupTopInset.current + 12.dp, end = SetupGutter, bottom = 6.dp)
                    .onKeyEvent { event ->
                        val escape = event.type == KeyEventType.KeyDown && event.key == Key.Escape
                        if (escape) onMenuDismiss()
                        escape
                    }
                    .focusRequester(focus)
                    .focusable(),
                verticalArrangement = Arrangement.Bottom,
            ) {
                LanguageMenu(languages, onLanguagePicked, Modifier.weight(1f, fill = false))
                SetupTextButton(language, onMenuDismiss, trailing = NyxIcons.ChevronUp, onClickLabel = changeLanguage)
            }
        }
    }
}

@Composable
private fun LanguageMenu(languages: List<Language>, onPicked: (String) -> Unit, modifier: Modifier = Modifier) {
    val colors = NyxTheme.colors
    Column(
        modifier = modifier
            .width(220.dp)
            .clip(MenuShape)
            .background(colors.sheetGlass)
            .border(0.5.dp, colors.glassRim, MenuShape)
            .verticalScroll(rememberScrollState())
            .selectableGroup()
            .padding(6.dp),
    ) {
        languages.forEach { language ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.content.copy(alpha = if (language.isSelected) PICKED_ALPHA else 0f))
                    .selectable(selected = language.isSelected, role = Role.RadioButton) { onPicked(language.code) }
                    .height(36.dp)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = language.displayName, style = SetupBody.copy(fontSize = 14.sp), color = colors.content, modifier = Modifier.weight(1f))
                if (language.isSelected) NyxIcon(glyph = NyxIcons.Check, contentDescription = null, tint = colors.content, modifier = Modifier.size(16.dp))
            }
        }
    }
}
