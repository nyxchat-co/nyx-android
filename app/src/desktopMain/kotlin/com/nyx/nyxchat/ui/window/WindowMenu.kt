package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.ui.components.glassBlur
import com.nyx.nyxchat.ui.components.sheetPanel
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.BackHandler
import com.nyx.nyxchat.ui.platform.onSecondaryClick
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlin.math.roundToInt

private val MenuShape = RoundedCornerShape(14.dp)
private val MenuItemShape = RoundedCornerShape(9.dp)
private val MenuGap = 4.dp
private val AboveGap = 8.dp
private val WindowMargin = 8.dp
private const val MENU_SCRIM_ALPHA = 0.25f

/**
 * What a menu belongs to, in the coordinates of the root: it stays sharp while everything around it is blurred.
 * The menu of a row of the chat list goes when the rows move.
 */
internal class MenuAnchor(val bounds: Rect, val corner: Dp, val ofRow: Boolean = false)

internal class OpenMenu(
    val label: String,
    val width: Dp,
    val anchor: MenuAnchor,
    val at: Offset?,
    val towardsStart: Boolean,
    val above: (@Composable () -> Unit)?,
    val content: (@Composable ColumnScope.() -> Unit)?,
)

/** The one menu of the window, and the blur behind it. */
@Stable
class WindowMenuState {
    internal var open by mutableStateOf<OpenMenu?>(null)
        private set

    internal val haze = HazeState()

    /**
     * Opens a menu under [anchor], or over it where there is no room: from the point [at] of the root on, or along the end
     * edge when it is null. With [towardsStart] it ends at the point instead, and goes no further than the start of [anchor].
     * [above] stands over the panel of the choices, and alone when there is no [content].
     */
    internal fun show(
        label: String,
        anchor: MenuAnchor,
        width: Dp,
        at: Offset? = null,
        towardsStart: Boolean = false,
        above: (@Composable () -> Unit)? = null,
        content: (@Composable ColumnScope.() -> Unit)?,
    ) {
        open = OpenMenu(label, width, anchor, at, towardsStart, above, content)
    }

    fun close() {
        open = null
    }

    /** Closes the menu of a row, whose place is no longer true once the rows move. */
    internal fun closeRowMenu() {
        if (open?.anchor?.ofRow == true) close()
    }

    /** Closes the menu only if it is still the one that belongs to [anchor]. */
    internal fun closeAt(anchor: MenuAnchor?) {
        if (anchor != null && open?.anchor === anchor) close()
    }

    /** A menu has gone and the field that had the focus before it waits for it. */
    internal var focusToRestore by mutableStateOf(false)
}

val LocalWindowMenu = staticCompositionLocalOf { WindowMenuState() }

/** Holds the window's [content] and draws its menu over it. */
@Composable
fun WindowMenuHost(state: WindowMenuState, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    var origin by remember { mutableStateOf(Offset.Zero) }
    val menu = state.open
    // The window's Escape asks the innermost handler first, so an open menu goes before the chat behind it
    BackHandler(enabled = menu != null, onBack = state::close)
    val focus = remember { FocusRequester() }
    if (menu != null) {
        DisposableEffect(Unit) {
            val saved = focus.saveFocusedChild()
            onDispose { if (saved) state.focusToRestore = true }
        }
    }
    LaunchedEffect(state.focusToRestore) {
        if (state.focusToRestore) {
            state.focusToRestore = false
            focus.restoreFocusedChild()
        }
    }
    // What the menu belongs to moves with the size of the window
    Box(modifier.fillMaxSize().onSizeChanged { state.close() }.onGloballyPositioned { origin = it.positionInRoot() }) {
        Box(
            Modifier
                .fillMaxSize()
                .focusRequester(focus)
                .focusGroup()
                .then(if (menu != null) Modifier.hazeSource(state.haze) else Modifier)
                .then(if (menu != null) Modifier.clearAndSetSemantics {} else Modifier),
        ) {
            CompositionLocalProvider(LocalWindowMenu provides state, content = content)
        }
        if (menu != null) CompositionLocalProvider(LocalWindowMenu provides state) { MenuLayer(menu, origin, state) }
    }
}

@Composable
private fun MenuLayer(menu: OpenMenu, origin: Offset, state: WindowMenuState) {
    val anchor = menu.anchor.bounds.translate(-origin)
    Box(
        Modifier
            .fillMaxSize()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = state::close)
            .onSecondaryClick(state::close),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .clip(AllBut(anchor, menu.anchor.corner))
                .glassBlur(state.haze)
                .background(NyxTheme.colors.scrim.copy(alpha = MENU_SCRIM_ALPHA)),
        )
    }
    Layout(content = { MenuPanel(menu) }, modifier = Modifier.fillMaxSize()) { measurables, constraints ->
        val margin = WindowMargin.roundToPx()
        val gap = MenuGap.roundToPx()
        val panel = measurables.single().measure(Constraints(maxWidth = constraints.maxWidth, maxHeight = (constraints.maxHeight - 2 * margin).coerceAtLeast(0)))
        val point = menu.at?.minus(origin)
        val rtl = layoutDirection == LayoutDirection.Rtl
        val left = when {
            point != null && menu.towardsStart ->
                if (rtl) {
                    point.x.roundToInt().coerceAtMost(anchor.right.roundToInt() - panel.width)
                } else {
                    (point.x.roundToInt() - panel.width).coerceAtLeast(anchor.left.roundToInt())
                }
            point != null -> point.x.roundToInt() - if (rtl) panel.width else 0
            rtl -> anchor.left.roundToInt()
            else -> anchor.right.roundToInt() - panel.width
        }
        val below = anchor.bottom.roundToInt() + gap
        val above = anchor.top.roundToInt() - gap - panel.height
        val top = if (below + panel.height + margin <= constraints.maxHeight || above < margin) below else above
        layout(constraints.maxWidth, constraints.maxHeight) {
            panel.place(
                left.coerceIn(margin, (constraints.maxWidth - panel.width - margin).coerceAtLeast(margin)),
                top.coerceIn(margin, (constraints.maxHeight - panel.height - margin).coerceAtLeast(margin)),
            )
        }
    }
}

@Composable
private fun MenuPanel(menu: OpenMenu) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(menu) { focus.requestFocus() }
    Column(
        modifier = Modifier
            // The keys stay in the menu: what lies under the blur must not take them
            .focusProperties { onExit = { cancelFocusChange() } }
            .focusGroup()
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (event.key) {
                    Key.DirectionDown -> focusManager.moveFocus(FocusDirection.Next)
                    Key.DirectionUp -> focusManager.moveFocus(FocusDirection.Previous)
                    else -> return@onKeyEvent false
                }
                true
            }
            .semantics { paneTitle = menu.label }
            .focusRequester(focus)
            .focusable(),
        verticalArrangement = Arrangement.spacedBy(AboveGap),
        horizontalAlignment = if (menu.towardsStart) Alignment.End else Alignment.Start,
    ) {
        menu.above?.let { above -> Box(Modifier.keepsPresses()) { above() } }
        menu.content?.let { content ->
            Column(
                modifier = Modifier
                    .width(menu.width)
                    .keepsPresses()
                    .sheetPanel(MenuShape)
                    .verticalScroll(rememberScrollState())
                    .padding(6.dp),
                content = content,
            )
        }
    }
}

/** A press between two choices does not reach the backdrop, which closes the menu. */
private fun Modifier.keepsPresses(): Modifier = pointerInput(Unit) {}

/**
 * One choice of a menu, which closes the menu first, with a line under it when [detail] is given, or its current [value] at the end.
 * [selected] is told to a screen reader for one of a set.
 */
@Composable
internal fun WindowMenuItem(
    icon: NyxGlyph?,
    text: String,
    onClick: () -> Unit,
    detail: String? = null,
    value: String? = null,
    destructive: Boolean = false,
    selected: Boolean? = null,
) {
    val window = LocalWindowMenu.current
    val color = if (destructive) NyxTheme.colors.errorTextSoft else NyxTheme.colors.content
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MenuItemShape)
            .clickable(role = Role.Button) {
                window.close()
                onClick()
            }
            .semantics { selected?.let { this.selected = it } }
            .padding(horizontal = 10.dp, vertical = if (detail == null) 8.dp else 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = if (detail == null) Alignment.CenterVertically else Alignment.Top,
    ) {
        // A choice without a glyph keeps its place, so the names of a group line up
        Box(Modifier.size(18.dp)) { if (icon != null) NyxIcon(glyph = icon, contentDescription = null, tint = color, modifier = Modifier.fillMaxSize()) }
        Column(if (value == null) Modifier else Modifier.weight(1f)) {
            Text(text = text, style = MenuText.copy(fontWeight = if (detail == null) FontWeight.Normal else FontWeight.Medium), color = color)
            if (detail != null) Text(text = detail, style = MenuDetail, color = NyxTheme.colors.contentSecondary)
        }
        if (value != null) Text(text = value, style = MenuDetail, color = NyxTheme.colors.contentSecondary)
    }
}

/** One value of a menu that picks among several, with a check at the [chosen] one. */
@Composable
internal fun WindowMenuChoice(text: String, chosen: Boolean, onClick: () -> Unit) {
    val window = LocalWindowMenu.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MenuItemShape)
            .selectable(selected = chosen, role = Role.RadioButton) {
                window.close()
                onClick()
            }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(18.dp)) {
            if (chosen) NyxIcon(glyph = NyxIcons.Check, contentDescription = null, tint = NyxTheme.colors.content, modifier = Modifier.fillMaxSize())
        }
        Text(text = text, style = MenuText, color = NyxTheme.colors.content)
    }
}

/** The thin line between two groups of choices. */
@Composable
internal fun WindowMenuDivider() {
    Box(Modifier.padding(horizontal = 10.dp, vertical = 6.dp).fillMaxWidth().height(1.dp).background(NyxTheme.colors.content.copy(alpha = LINE_ALPHA)))
}

/** A line of a menu that says something and does nothing. */
@Composable
internal fun WindowMenuNote(text: String) {
    Text(text = text, style = MenuDetail, color = NyxTheme.colors.contentSecondary, modifier = Modifier.padding(start = 10.dp, top = 6.dp, end = 10.dp, bottom = 8.dp))
}

private val MenuText = TextStyle(fontFamily = Inter, fontSize = 14.sp, lineHeight = 20.sp)
private val MenuDetail = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 18.sp)

/** Everything except [hole], a rectangle with rounded corners. */
private class AllBut(private val hole: Rect, private val corner: Dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val radius = CornerRadius(with(density) { corner.toPx() })
        return Outline.Generic(
            Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(size.toRect())
                addRoundRect(RoundRect(hole, radius))
            },
        )
    }
}
