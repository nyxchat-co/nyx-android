package com.nyx.nyxchat.ui.backup

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.FloatingActionArea
import com.nyx.nyxchat.ui.components.FloatingBottomAction
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.components.NoPersonalizedLearning
import com.nyx.nyxchat.ui.components.ScreenTitle
import com.nyx.nyxchat.ui.components.ScrollTitleBar
import com.nyx.nyxchat.ui.components.rememberGone
import com.nyx.nyxchat.ui.components.rememberTitleFade
import com.nyx.nyxchat.ui.platform.formatFileSize
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.utils.rememberPlatformContext

/**
 * The frame of every backup and transfer screen: the Settings sub-screen header over a scrolling column. With
 * [onBack] a thin bar holds the arrow and the large title and subtitle scroll away under it (see [ScrollTitleBar]);
 * null hides the arrow, for the onboarding steps that must be left through their own Cancel, and then there is no
 * bar and the title scrolls with the content, so a step the person types in keeps its room on a low screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupScaffold(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scroll = rememberScrollState()
    val fade = rememberTitleFade()
    val titleGone = fade.rememberGone(scroll)
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { if (onBack != null) ScrollTitleBar(title, titleGone, onBack) },
        contentWindowInsets = contentInsets(hasBar = onBack != null),
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                // Inside the scroll's parent, so the keyboard shrinks the viewport and the focused field scrolls into view
                .imePadding()
                .verticalScroll(scroll)
                .padding(bottom = Dimensions.spacingXLarge),
        ) {
            ScreenTitle(
                title = title,
                fade = fade,
                hasBack = onBack != null,
                modifier = Modifier.padding(horizontal = Dimensions.contentPaddingHorizontal),
                subtitle = subtitle,
            )
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = Dimensions.contentPaddingHorizontal),
                verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
                content = content,
            )
        }
    }
}

/** With no top bar of its own the Scaffold would add the status bar's inset, which the old top bar never had. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun contentInsets(hasBar: Boolean): WindowInsets {
    val insets = ScaffoldDefaults.contentWindowInsets
    return if (hasBar) insets else insets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
}

/**
 * [BackupScaffold] with a lone main button floating at the bottom, as [FloatingBottomAction] places it: [button] gets
 * the modifier that seats it, [showButton] false leaves the steps without a main action as plain content. The content
 * scrolls under the button and ends in a spacer as tall as it; give a text field [FloatingActionArea.liftedOverButton]
 * so the keyboard lifts it clear of the button. The header is that of [BackupScaffold].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupActionScaffold(
    title: String,
    button: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    showButton: Boolean = true,
    content: @Composable ColumnScope.(FloatingActionArea) -> Unit,
) {
    val scroll = rememberScrollState()
    val fade = rememberTitleFade()
    val titleGone = fade.rememberGone(scroll)
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { if (onBack != null) ScrollTitleBar(title, titleGone, onBack) },
        contentWindowInsets = contentInsets(hasBar = onBack != null),
    ) { paddingValues ->
        FloatingBottomAction(
            modifier = Modifier.padding(paddingValues),
            button = button,
            showButton = showButton,
        ) {
            val area = this
            Column(modifier = Modifier.fillMaxSize().verticalScroll(scroll)) {
                ScreenTitle(
                    title = title,
                    fade = fade,
                    hasBack = onBack != null,
                    modifier = Modifier.padding(horizontal = Dimensions.contentPaddingHorizontal),
                    subtitle = subtitle,
                )
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = Dimensions.contentPaddingHorizontal),
                    verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
                ) {
                    content(area)
                    Spacer(modifier = Modifier.height(area.buttonHeight))
                }
            }
        }
    }
}

/** The main button of a [BackupActionScaffold] step, with an optional text button under it. */
@Composable
fun BackupBottomActions(
    primaryText: String,
    onPrimary: () -> Unit,
    modifier: Modifier = Modifier,
    primaryEnabled: Boolean = true,
    secondaryText: String? = null,
    onSecondary: () -> Unit = {},
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(Dimensions.buttonGap)) {
        GlassButton(
            text = primaryText,
            onClick = onPrimary,
            fillMaxWidth = true,
            enabled = primaryEnabled,
            size = ButtonSize.Large,
            fitOneLine = true,
        )
        if (secondaryText != null) {
            FlatButton(
                text = secondaryText,
                onClick = onSecondary,
                fillMaxWidth = true,
                size = ButtonSize.Medium,
                fitOneLine = true,
            )
        }
    }
}

/**
 * The recovery phrase as a numbered grid, row by row so the numbers read 1, 2, 3 across. A word is
 * data the user copies onto paper, so it is never cut: the grid takes the most columns, up to
 * three, in which the widest word of this phrase still fits its cell at the device's width and
 * font size.
 */
@Composable
fun PhraseGrid(words: List<String>, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val wordStyle = MaterialTheme.typography.bodyLarge
    val numberStyle = MaterialTheme.typography.labelSmall
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val columns = remember(words, maxWidth, density, wordStyle, numberStyle) {
            fun widthOf(text: String, style: TextStyle) = measurer.measure(text, style, softWrap = false, maxLines = 1).size.width
            val chrome = with(density) { (Dimensions.paddingSmall * 2 + Dimensions.spacingXSmall).toPx() }
            val needed = chrome + widthOf(words.size.toString(), numberStyle) + (words.maxOfOrNull { widthOf(it, wordStyle) } ?: 0)
            val gap = with(density) { Dimensions.spacingSmall.toPx() }
            val total = with(density) { maxWidth.toPx() }
            (MAX_PHRASE_COLUMNS downTo 2).firstOrNull { (total - gap * (it - 1)) / it >= needed } ?: 1
        }
        Column(verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall)) {
            words.chunked(columns).forEachIndexed { row, rowWords ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall)) {
                    rowWords.forEachIndexed { column, word ->
                        PhraseCell(number = row * columns + column + 1, word = word, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun PhraseCell(number: Int, word: String, modifier: Modifier = Modifier) {
    val description = stringResource(R.string.backup_phrase_word_content_desc, number, word)
    Row(
        modifier = modifier
            .background(
                MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SURFACE_ALPHA),
                RoundedCornerShape(Dimensions.cornerRadiusLarge),
            )
            .border(
                Dimensions.borderWidthThin,
                MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.BORDER_ALPHA),
                RoundedCornerShape(Dimensions.cornerRadiusLarge),
            )
            .padding(horizontal = Dimensions.paddingSmall, vertical = Dimensions.spacingSmall)
            .clearAndSetSemantics { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = number.toString(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SUPPORTING_ALPHA),
        )
        Text(
            text = word,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * A box for recovery-phrase words over a [TextFieldState]: the text stays in the field's own
 * buffer, never in a `String` the screen or a view model holds, and the buffer is not saved across
 * process death. [multiLine] takes the whole phrase, typed or pasted; otherwise it is one word.
 * The keyboard is asked to keep what is typed out of its dictionary.
 */
@Composable
fun PhraseTextField(
    state: TextFieldState,
    label: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    multiLine: Boolean = false,
    imeAction: ImeAction = ImeAction.Next,
) {
    NoPersonalizedLearning {
        GlassTextField(
            state = state,
            label = label,
            modifier = modifier,
            isError = isError,
            multiLine = multiLine,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Password,
                imeAction = imeAction,
            ),
        )
    }
}

/** The text of a [TextFieldState] as a fresh array, to hand to a view model that wipes it. */
fun TextFieldState.toCharArray(): CharArray {
    val text = this.text
    return CharArray(text.length) { text[it] }
}

/** A spinner with a [message] that the screen reader announces as it changes, and optionally the amount moved so far. */
@Composable
fun ProgressPanel(
    message: String,
    modifier: Modifier = Modifier,
    bytes: Long? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = Dimensions.spacingLarge),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
    ) {
        CircularProgressIndicator(color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA))
        Text(
            text = message,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
            // Only the phase message is announced; the growing byte count stays out of the live region.
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (bytes != null && bytes > 0) {
            Text(
                text = formatFileSize(rememberPlatformContext(), bytes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
            )
        }
    }
}

/** An error line the screen reader speaks the moment it appears. */
@Composable
fun ErrorLine(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Assertive },
    )
}

private const val MAX_PHRASE_COLUMNS = 3
