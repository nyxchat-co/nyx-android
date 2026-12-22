package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.theme.Dimensions
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

internal class FocusedField(val requester: BringIntoViewRequester, val size: () -> IntSize)

/** What the content of a [FloatingBottomAction] needs to know about the button over it. */
@Stable
class FloatingActionArea internal constructor() {
    /** The button with its margins, keyboard left out; zero while there is no button. End scrolling content with a spacer this tall. */
    var buttonHeight by mutableStateOf(0.dp)
        internal set

    internal var focused: FocusedField? by mutableStateOf(null)

    /** Marks a field to lift clear of the button when the keyboard settles, whichever of several has focus. */
    fun Modifier.liftedOverButton(): Modifier = composed {
        val requester = remember { BringIntoViewRequester() }
        var size by remember { mutableStateOf(IntSize.Zero) }
        bringIntoViewRequester(requester)
            .onSizeChanged { size = it }
            .onFocusChanged { if (it.hasFocus) focused = FocusedField(requester) { size } }
    }
}

/**
 * A lone bottom button that floats over scrolling content, with nothing drawn behind it: the
 * content fills the screen down to the keyboard and scrolls under the button, and ends with a
 * spacer of [FloatingActionArea.buttonHeight]. When the keyboard settles, the field marked with
 * [FloatingActionArea.liftedOverButton] is brought into view clear of the button.
 */
@Composable
fun FloatingBottomAction(
    button: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    showButton: Boolean = true,
    content: @Composable FloatingActionArea.() -> Unit,
) {
    val area = remember { FloatingActionArea() }
    val density = LocalDensity.current
    LiftFieldWithKeyboard(area)
    Box(modifier = modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize().imePadding()) { area.content() }
        if (showButton) {
            button(
                Modifier
                    .align(Alignment.BottomCenter)
                    .bottomAction { area.buttonHeight = with(density) { it.height.toDp() } }
                    // Over a tall keyboard two buttons may not fit: they run up over the content, never squeezed flat
                    .wrapContentHeight(Alignment.Bottom, unbounded = true),
            )
        }
    }
    LaunchedEffect(showButton) { if (!showButton) area.buttonHeight = 0.dp }
}

/**
 * The sheet form of [FloatingBottomAction], for a [BottomSheetModal] with `scrollable = false` or a bounded column: the
 * content scrolls inside the sheet and ends in a spacer as tall as [buttons], which float at the bottom of the sheet
 * with no container of their own, stacked with [Dimensions.buttonGap] between them. The sheet already rides the
 * keyboard, so no inset is added here. Pass `Modifier.weight(1f, fill = false)` as [modifier] inside a column.
 */
@Composable
fun FloatingSheetActions(
    buttons: @Composable ColumnScope.() -> Unit,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 24.dp,
    content: @Composable FloatingActionArea.() -> Unit,
) {
    val area = remember { FloatingActionArea() }
    val density = LocalDensity.current
    LiftFieldWithKeyboard(area)
    Box(modifier = modifier) {
        Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            area.content()
            Spacer(modifier = Modifier.height(area.buttonHeight))
        }
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .onSizeChanged { area.buttonHeight = with(density) { it.height.toDp() } }
                .padding(start = horizontalPadding, end = horizontalPadding, top = Dimensions.sectionGap, bottom = Dimensions.spacingMedium),
            verticalArrangement = Arrangement.spacedBy(Dimensions.buttonGap),
            content = buttons,
        )
    }
}

/** When the keyboard settles, brings the field marked in [area] into view with room for the buttons under it. */
@Composable
private fun LiftFieldWithKeyboard(area: FloatingActionArea) {
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    LaunchedEffect(area) {
        snapshotFlow { ime.getBottom(density) }.collectLatest { bottom ->
            if (bottom > 0) {
                delay(KEYBOARD_SETTLE_MS)
                val field = area.focused ?: return@collectLatest
                val size = field.size()
                val below = with(density) { area.buttonHeight.toPx() }
                field.requester.bringIntoView(Rect(0f, 0f, size.width.toFloat(), size.height + below))
            }
        }
    }
}

/** How long the keyboard inset must stay put before the field is lifted over the button. */
private const val KEYBOARD_SETTLE_MS = 50L
