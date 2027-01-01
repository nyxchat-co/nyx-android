package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nyx.nyxchat.ui.security.SecureDialogWindow
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import com.nyx.nyxchat.ui.whistles.components.WhistleDefaults
import dev.chrisbanes.haze.HazeState

/**
 * Where a modal stands. The default is the phone's: a sheet at the bottom edge, drawn by the modal itself.
 *
 * @param window the dialog window of a panel in the middle of a desktop window; null on the phone
 */
@Immutable
internal class ModalLook(val window: ((dismissible: Boolean) -> DialogProperties)? = null) {
    val isWindow: Boolean = window != null
    val textAlign: TextAlign = if (isWindow) TextAlign.Start else TextAlign.Center
    val alignment: Alignment.Horizontal = if (isWindow) Alignment.Start else Alignment.CenterHorizontally
}

internal val LocalModalLook = staticCompositionLocalOf { ModalLook() }

internal val PanelWidth = 400.dp
private val PanelMargin = 24.dp
private val PanelPadding = PaddingValues(24.dp)
private val BlockGap = 20.dp

/**
 * The dialog window, backdrop and panel of a modal. On the phone [content] draws the sheet and puts it
 * at the bottom edge. In a window this draws one panel in the middle, over the theme's scrim, and
 * [content] fills it (see [sheetOnPhone]). The panel holds the focus, so Enter presses nothing until
 * a control is chosen.
 *
 * @param onDismiss a tap on the backdrop, Back or Escape; null for a modal that only its buttons close
 * @param properties the phone's dialog window
 * @param scrim the phone's backdrop
 * @param blursBehind false for a screen that blurs its own content
 * @param scrolls false for content that scrolls by itself
 * @param width the widest a window's panel is
 * @param top how far under the window's top its panel starts; null puts it in the middle
 */
@Composable
internal fun ModalFrame(
    onDismiss: (() -> Unit)?,
    modifier: Modifier = Modifier,
    properties: DialogProperties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = onDismiss != null, dismissOnClickOutside = false),
    scrim: Color = MaterialTheme.colorScheme.background.copy(alpha = WhistleDefaults.SCRIM_ALPHA),
    dismissLabel: String? = null,
    hazeState: HazeState? = null,
    blursBehind: Boolean = true,
    scrolls: Boolean = true,
    width: Dp = PanelWidth,
    top: Dp? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val look = LocalModalLook.current
    rememberModalHaze(hazeState, enabled = blursBehind)

    // A window's backdrop stays still under the pointer
    val indication = if (look.isWindow) null else LocalIndication.current

    Dialog(
        onDismissRequest = { onDismiss?.invoke() },
        properties = look.window?.invoke(onDismiss != null) ?: properties,
    ) {
        SecureDialogWindow()
        Box(modifier = modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(if (look.isWindow) NyxTheme.colors.scrim else scrim)
                    .then(
                        if (onDismiss != null) {
                            Modifier.clickable(interactionSource = null, indication = indication, onClickLabel = dismissLabel, onClick = onDismiss)
                        } else {
                            Modifier
                        },
                    ),
            )
            if (look.isWindow) {
                val place = if (top == null) Modifier.align(Alignment.Center) else Modifier.align(Alignment.TopCenter).padding(top = top - PanelMargin)
                WindowPanel(scrolls, width, place, content)
            } else {
                content()
            }
        }
    }
}

@Composable
private fun WindowPanel(scrolls: Boolean, width: Dp, modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
    val focus = remember { FocusRequester() }
    // Launched ahead of the content, so a field that asks for the focus itself still gets it
    LaunchedEffect(Unit) { focus.requestFocus() }
    Box(
        modifier = modifier
            .padding(PanelMargin)
            .widthIn(max = width)
            .fillMaxWidth()
            .sheetPanel(RoundedCornerShape(Dimensions.modalCornerRadius))
            // A tap on the panel does not reach the backdrop under it
            .pointerInput(Unit) {}
            .focusRequester(focus)
            .focusable()
            .then(if (scrolls) Modifier.verticalScroll(rememberScrollState()) else Modifier),
        content = content,
    )
}

/** The phone's drawing of its own panel, [sheet]. In a window the panel is there already, and the content is only padded into it. */
@Composable
internal fun Modifier.sheetOnPhone(window: PaddingValues = PanelPadding, sheet: @Composable Modifier.() -> Modifier): Modifier = if (LocalModalLook.current.isWindow) fillMaxWidth().padding(window) else sheet()

/** [sheetOnPhone] with the sheet of a confirmation: a hairline around the surface colour, and [vertical] room in it. */
@Composable
internal fun Modifier.confirmationSheet(vertical: Dp = Dimensions.paddingMedium): Modifier = sheetOnPhone {
    val shape = RoundedCornerShape(topStart = Dimensions.modalCornerRadius, topEnd = Dimensions.modalCornerRadius)
    fillMaxWidth()
        .background(color = MaterialTheme.colorScheme.surface, shape = shape)
        .border(
            width = Dimensions.borderWidthThin,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.BORDER_ALPHA),
            shape = shape,
        )
        .padding(horizontal = Dimensions.contentPaddingHorizontal, vertical = vertical)
}

/** The title of a panel in a window. */
@Composable
internal fun WindowTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleLarge.tracked(),
        color = NyxTheme.colors.content,
        modifier = modifier.semantics { heading() },
    )
}

/** The buttons of a panel in a window: in a row at its end, the quiet ones before the main one. */
@Composable
internal fun WindowActions(modifier: Modifier = Modifier, content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
        content = content,
    )
}

/** A question or a notice as a window shows it: the title and the text, then [extra], then [actions] in a row. */
@Composable
internal fun WindowNotice(
    title: String?,
    message: String,
    extra: @Composable () -> Unit = {},
    actions: @Composable FlowRowScope.() -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(PanelPadding),
        verticalArrangement = Arrangement.spacedBy(BlockGap),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Dimensions.textGap)) {
            title?.let { WindowTitle(it) }
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = if (title == null) NyxTheme.colors.content else NyxTheme.colors.contentSecondary,
            )
        }
        extra()
        WindowActions(content = actions)
    }
}

/**
 * The two answers of a confirmation, the main one and the quiet one: under each other across the
 * phone's sheet, or in a row at the end of a window's panel. Without [cancel] there is one answer.
 */
@Composable
internal fun ConfirmationActions(
    confirm: String,
    onConfirm: () -> Unit,
    cancel: String?,
    onCancel: () -> Unit,
    confirmEnabled: Boolean = true,
) {
    if (LocalModalLook.current.isWindow) {
        WindowActions(Modifier.padding(top = BlockGap - Dimensions.textGap)) {
            cancel?.let { FlatButton(text = it, onClick = onCancel, size = ButtonSize.Window) }
            GlassButton(text = confirm, onClick = onConfirm, size = ButtonSize.Window, enabled = confirmEnabled, icon = null)
        }
    } else {
        Column(
            modifier = Modifier.fillMaxWidth().padding(top = Dimensions.sectionGap - Dimensions.textGap),
            verticalArrangement = Arrangement.spacedBy(Dimensions.buttonGap),
        ) {
            GlassButton(
                text = confirm,
                onClick = onConfirm,
                fillMaxWidth = true,
                enabled = confirmEnabled,
                icon = null,
                size = ButtonSize.Medium,
                fitOneLine = true,
            )
            cancel?.let {
                FlatButton(
                    text = it,
                    onClick = onCancel,
                    fillMaxWidth = true,
                    size = ButtonSize.Medium,
                    fitOneLine = true,
                )
            }
        }
    }
}
