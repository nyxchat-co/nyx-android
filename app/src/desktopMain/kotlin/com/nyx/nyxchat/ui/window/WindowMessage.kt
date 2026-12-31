package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.chat.LocalBubbleModifier
import com.nyx.nyxchat.ui.chat.MessageMenuUi
import com.nyx.nyxchat.ui.chat.ReactionChoicesUi
import com.nyx.nyxchat.ui.chat.components.ReactionPickerBar
import com.nyx.nyxchat.ui.chat.components.icon
import com.nyx.nyxchat.ui.chat.components.labelRes
import com.nyx.nyxchat.ui.chat.selection.MessageAction
import com.nyx.nyxchat.ui.components.GlassHaze
import com.nyx.nyxchat.ui.components.LocalGlassHaze
import com.nyx.nyxchat.ui.components.glassFill
import com.nyx.nyxchat.ui.components.glassGround
import com.nyx.nyxchat.ui.components.rememberGlassHaze
import com.nyx.nyxchat.ui.components.sheetPanel
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.onMenuKey
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme

private val MessageMenuWidth = 232.dp
private val ReactionShape = RoundedCornerShape(24.dp)
private val ReactionTarget = 38.dp
private val HoverShape = RoundedCornerShape(19.dp)
private val HoverButton = 34.dp
private val HoverButtonCorner = 17.dp
private val HoverIcon = 18.dp
private val HoverGap = 8.dp

/**
 * One message of the window: a press of the secondary button opens its menu at the pointer, and while the pointer is over
 * the row a few buttons stand at the free side of its bubble. It also takes the keyboard, where the menu key opens the menu
 * and [stop] says where Tab and the arrows lead. The buttons blur what [ground] holds and the message itself.
 */
@Composable
internal fun WindowMessage(
    menu: (() -> MessageMenuUi?)?,
    own: Boolean,
    stop: MessageStop = remember { MessageStop() },
    ground: GlassHaze = rememberGlassHaze(),
    content: @Composable (onMenu: (() -> Unit)?) -> Unit,
) {
    val window = LocalWindowMenu.current
    val label = stringResource(R.string.chat_more_options)
    val current by rememberUpdatedState(menu)
    val place = remember { MessagePlace() }
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val self = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val rim = NyxTheme.colors.content
    val openAt = remember(window, label) {
        { at: Offset?, towardsStart: Boolean ->
            val ui = current?.invoke()
            val anchor = place.anchor()
            if (ui != null && anchor != null) window.showMessageMenu(label, ui, anchor, at, towardsStart)
        }
    }
    val openMenu = remember(openAt) { { openAt(place.pointerInRoot(), false) } }
    // The buttons stand beside the bubble, and what they open goes back over it
    val openMore = remember(openAt, own) { { openAt(place.pointerInRoot(), !own) } }
    val openReactions = remember(window, label, own) {
        {
            val choices = current?.invoke()?.reactions
            val anchor = place.anchor()
            if (choices != null && anchor != null) {
                window.show(label, anchor, MessageMenuWidth, place.pointerInRoot(), towardsStart = !own, above = { QuickReactions(choices, window::close) }, content = null)
            }
        }
    }
    // A bubble that moves or goes leaves its menu pointing at nothing
    val bubble = remember(window, rim) {
        Modifier
            .onGloballyPositioned {
                place.bubble = it
                if (place.shown?.bounds != it.boundsInRoot()) window.closeAt(place.shown)
            }
            // Where the keyboard is
            .drawWithContent {
                drawContent()
                if (focused) drawRoundRect(rim, cornerRadius = CornerRadius(Dimensions.cornerRadiusXLarge.toPx()), style = Stroke(1.dp.toPx()))
            }
    }
    DisposableEffect(window) { onDispose { window.closeAt(place.shown) } }
    DisposableEffect(stop) { onDispose { stop.forget(self) } }
    val startIsFree = own == (LocalLayoutDirection.current == LayoutDirection.Ltr)

    Layout(
        content = {
            Box(if (hovered) Modifier.glassGround(ground, layer = 1f) else Modifier, propagateMinConstraints = true) {
                CompositionLocalProvider(LocalBubbleModifier provides bubble) { content(openMenu.takeIf { menu != null }) }
            }
            if (hovered) {
                menu?.invoke()?.let {
                    CompositionLocalProvider(LocalGlassHaze provides ground) { HoverButtons(it, openReactions, openMore) }
                }
            }
        },
        modifier = Modifier
            .onGloballyPositioned { place.row = it }
            .then(stop.row(self, focusManager))
            .then(
                if (menu == null) {
                    Modifier
                } else {
                    // Its own focus only: a link or a picture inside has its own
                    Modifier.onFocusChanged { focused = it.isFocused }.onMenuKey { openAt(null, false) }.focusable()
                },
            )
            .hoverable(hover)
            .pointerInput(place) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull()?.let { place.pointer = it.position }
                    }
                }
            },
    ) { measurables, constraints ->
        val row = measurables.first().measure(constraints)
        val buttons = measurables.getOrNull(1)?.measure(Constraints())
        layout(row.width, row.height) {
            row.place(0, 0)
            val bounds = place.shownBubbleInRow() ?: return@layout
            buttons?.let {
                val gap = HoverGap.roundToPx()
                val x = if (startIsFree) bounds.left.toInt() - gap - it.width else bounds.right.toInt() + gap
                it.place(x.coerceIn(0, (row.width - it.width).coerceAtLeast(0)), bounds.center.y.toInt() - it.height / 2)
            }
        }
    }
}

/**
 * The messages of a chat are one Tab stop: Tab leads on to what is under them and Shift+Tab to the header, both come back
 * to the message they left, and the arrows move between the messages. Enter leads into one, to its links, pictures and
 * reactions, where the arrows move on.
 */
internal class MessageStop {
    private val arrows = mapOf(
        Key.DirectionUp to FocusDirection.Up,
        Key.DirectionDown to FocusDirection.Down,
        Key.DirectionLeft to FocusDirection.Left,
        Key.DirectionRight to FocusDirection.Right,
    )
    private val aboveList = FocusRequester()
    private val belowList = FocusRequester()

    /** The message Tab comes back to; none until one had the focus, or once it has been scrolled away. */
    private var current: FocusRequester? = null

    val above: Modifier = Modifier.focusRequester(aboveList).focusGroup()
    val below: Modifier = Modifier.focusRequester(belowList).focusGroup()
    val list: Modifier = Modifier
        .focusProperties {
            onEnter = { current?.requestFocus() }
            // At the oldest and the newest message the arrows stay
            onExit = { if (requestedFocusDirection in arrows.values) cancelFocusChange() }
        }
        .focusGroup()

    fun forget(message: FocusRequester) {
        if (current === message) current = null
    }

    fun row(self: FocusRequester, focusManager: FocusManager): Modifier = Modifier
        .focusRequester(self)
        .onFocusChanged { if (it.hasFocus) current = self }
        .onPreviewKeyEvent { event ->
            // Where nothing under the messages takes the focus, Tab goes its usual way
            event.type == KeyEventType.KeyDown && event.key == Key.Tab && (if (event.isShiftPressed) aboveList else belowList).requestFocus(FocusDirection.Enter)
        }
        .onKeyEvent { event ->
            val direction = if (event.key == Key.Enter) FocusDirection.Enter else arrows[event.key]
            direction != null && event.type == KeyEventType.KeyDown && focusManager.moveFocus(direction)
        }
}

/** Where a message stands, read when it is asked for rather than on every frame. */
private class MessagePlace {
    var row: LayoutCoordinates? = null
    var bubble: LayoutCoordinates? = null
    var pointer = Offset.Zero

    /** The anchor of the last menu this message opened. */
    var shown: MenuAnchor? = null
        private set

    fun anchor(): MenuAnchor? = bubble?.takeIf { it.isAttached }
        ?.let { MenuAnchor(it.boundsInRoot(), Dimensions.cornerRadiusXLarge) }
        .also { shown = it }

    fun pointerInRoot(): Offset? = row?.takeIf { it.isAttached }?.localToRoot(pointer)

    /** The part of the bubble that is on the screen: the middle of a long message may be scrolled out of it. */
    fun shownBubbleInRow(): Rect? {
        val row = row?.takeIf { it.isAttached } ?: return null
        return bubble?.takeIf { it.isAttached }?.boundsInRoot()?.translate(-row.localToRoot(Offset.Zero))
    }
}

/** React, Reply and More, for the pointer alone: a screen reader opens the menu with the long press of the message. */
@Composable
private fun HoverButtons(ui: MessageMenuUi, onReact: () -> Unit, onMore: () -> Unit) {
    Row(Modifier.clip(HoverShape).glassFill(HoverShape).padding(2.dp)) {
        if (ui.reactions != null) HoverButton(NyxIcons.MoodSmile, stringResource(R.string.settings_double_tap_react), onReact)
        ui.onReply?.let { HoverButton(NyxIcons.ArrowBackUp, stringResource(R.string.chat_reply_action), it) }
        HoverButton(NyxIcons.DotsVertical, stringResource(R.string.chat_more_options), onMore)
    }
}

@Composable
private fun HoverButton(icon: NyxGlyph, label: String, onClick: () -> Unit) {
    WindowIconButton(icon, label, onClick, Modifier.focusProperties { canFocus = false }, iconSize = HoverIcon, size = HoverButton, corner = HoverButtonCorner)
}

@Composable
private fun QuickReactions(choices: ReactionChoicesUi, close: () -> Unit) {
    ReactionPickerBar(
        slots = choices.slots,
        held = choices.held,
        onPick = {
            close()
            choices.onPick(it)
        },
        onMore = {
            close()
            choices.onMore()
        },
        modifier = Modifier.width(ReactionTarget * (choices.slots.size + 1) + Dimensions.spacingSmall * 2).sheetPanel(ReactionShape),
        target = ReactionTarget,
    )
}

private fun WindowMenuState.showMessageMenu(label: String, ui: MessageMenuUi, anchor: MenuAnchor, at: Offset?, towardsStart: Boolean) {
    show(label, anchor, MessageMenuWidth, at, towardsStart, above = ui.reactions?.let { { QuickReactions(it, ::close) } }) {
        ui.onReply?.let { WindowMenuItem(NyxIcons.ArrowBackUp, stringResource(R.string.chat_reply_action), it) }
        ui.actions.filter { it != MessageAction.DELETE }.forEach { action ->
            WindowMenuItem(action.icon(), stringResource(action.labelRes()), { ui.onAction(action) })
        }
        WindowMenuItem(NyxIcons.Check, stringResource(R.string.message_action_select_messages), ui.onSelect)
        if (MessageAction.DELETE in ui.actions) {
            WindowMenuDivider()
            WindowMenuItem(
                MessageAction.DELETE.icon(),
                stringResource(MessageAction.DELETE.labelRes()),
                { ui.onAction(MessageAction.DELETE) },
                destructive = true,
            )
        }
    }
}
