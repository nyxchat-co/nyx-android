package com.nyx.nyxchat.ui.window.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.ui.components.ScrollbarOverlay
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import com.nyx.nyxchat.ui.window.LINE_ALPHA
import com.nyx.nyxchat.ui.window.LocalWindowMenu
import com.nyx.nyxchat.ui.window.MenuAnchor
import com.nyx.nyxchat.ui.window.WindowMenuChoice

/** The way back a page offers where the list is not beside it. */
class SettingsBack(val label: String, val onClick: () -> Unit)

internal val RowLabel = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp)
internal val RowDetail = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 19.sp)
private val PageTitle = TextStyle(fontFamily = BricolageGrotesque, fontWeight = FontWeight.Normal, fontSize = 32.sp, lineHeight = 38.sp)
private val HeadingText = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 18.sp)

private val PageWidth = 580.dp
private val CompactWidth = 600.dp
private val CardShape = RoundedCornerShape(16.dp)
private val ChoiceShape = RoundedCornerShape(14.dp)
private val ValueCorner = 10.dp
private val ValueShape = RoundedCornerShape(ValueCorner)
private val MenuWidth = 190.dp
private const val CARD_ALPHA = 0.05f
private const val BUTTON_ALPHA = 0.08f
private const val OFF_TRACK_ALPHA = 0.2f
private const val EDGE_ALPHA_DARK = 0.3f
private const val EDGE_ALPHA_LIGHT = 0.18f

/** A page of Settings: [title] over its [content], in a column in the middle of the pane. */
@Composable
internal fun SettingsPage(title: String, back: SettingsBack? = null, content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val padding = if (maxWidth < CompactWidth) PaddingValues(20.dp, 16.dp, 20.dp, 24.dp) else PaddingValues(32.dp, 48.dp, 32.dp, 32.dp)
        ScrollbarOverlay(scroll, Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(padding), horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.widthIn(max = PageWidth).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        back?.let { BackLink(it) }
                        Text(
                            text = title,
                            style = PageTitle.copy(letterSpacing = tracked((-1.6).sp)),
                            color = NyxTheme.colors.content,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                    content()
                }
            }
        }
    }
}

@Composable
private fun BackLink(back: SettingsBack) {
    Row(
        modifier = Modifier
            .offset(x = (-8).dp)
            .height(36.dp)
            .clip(ValueShape)
            .clickable(role = Role.Button, onClick = back.onClick)
            .padding(start = 6.dp, end = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NyxIcon(glyph = NyxIcons.ChevronLeft, contentDescription = null, tint = NyxTheme.colors.contentSecondary, modifier = Modifier.size(16.dp))
        Text(back.label, style = RowDetail, color = NyxTheme.colors.contentSecondary)
    }
}

/** A group of a page under its [heading]. */
@Composable
internal fun SettingsGroup(heading: String, content: @Composable () -> Unit) {
    Column {
        Text(
            text = heading,
            style = HeadingText,
            color = NyxTheme.colors.contentSecondary,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp).semantics { heading() },
        )
        content()
    }
}

@Composable
internal fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(CardShape).background(NyxTheme.colors.content.copy(alpha = CARD_ALPHA)), content = content)
}

/** A row of a card: what it is, a line about it, and at its end a value or a sign of what a click does. */
@Composable
internal fun SettingsRow(
    label: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    onClick: (() -> Unit)? = null,
    labelColor: Color = NyxTheme.colors.content,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowText(label, detail, Modifier.weight(1f), labelColor)
        trailing()
    }
}

@Composable
private fun RowText(label: String, detail: String?, modifier: Modifier, labelColor: Color = NyxTheme.colors.content) {
    Column(modifier) {
        Text(label, style = RowLabel, color = labelColor)
        if (detail != null) Text(detail, style = RowDetail, color = NyxTheme.colors.contentSecondary, modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
internal fun RowGlyph(glyph: NyxGlyph, tint: Color = NyxTheme.colors.content) {
    NyxIcon(glyph = glyph, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
}

/** The line between two rows of a card. */
@Composable
internal fun RowLine() {
    Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(1.dp).background(NyxTheme.colors.content.copy(alpha = LINE_ALPHA)))
}

/** A row that turns something on and off; the whole row is the switch. */
@Composable
internal fun SettingsSwitchRow(label: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val colors = NyxTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowText(label, detail, Modifier.weight(1f))
        Box(
            Modifier
                .size(width = 42.dp, height = 24.dp)
                .background(if (checked) colors.content else colors.content.copy(alpha = OFF_TRACK_ALPHA), CircleShape)
                .padding(3.dp),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(Modifier.size(18.dp).background(if (checked) colors.background else colors.content, CircleShape))
        }
    }
}

/** The button at the end of a row that shows its value; [name] says whose value it is. */
@Composable
internal fun ValueButton(name: String, value: String, onClick: (MenuAnchor) -> Unit) {
    var bounds by remember { mutableStateOf(Rect.Zero) }
    Row(
        modifier = Modifier
            .onGloballyPositioned { bounds = it.boundsInRoot() }
            .height(34.dp)
            .clip(ValueShape)
            .background(NyxTheme.colors.content.copy(alpha = BUTTON_ALPHA))
            .clickable(role = Role.DropdownList) { onClick(MenuAnchor(bounds, ValueCorner)) }
            .semantics { contentDescription = name }
            .padding(start = 12.dp, end = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(value, style = RowDetail, color = NyxTheme.colors.content, maxLines = 1)
        NyxIcon(glyph = NyxIcons.ChevronDown, contentDescription = null, tint = NyxTheme.colors.content, modifier = Modifier.size(16.dp))
    }
}

/** A [ValueButton] whose value is picked from a menu under it. */
@Composable
internal fun <T> ValueMenu(name: String, options: List<T>, selected: T, label: @Composable (T) -> String, onPick: (T) -> Unit) {
    val menu = LocalWindowMenu.current
    var shown by remember { mutableStateOf<MenuAnchor?>(null) }
    DisposableEffect(menu) { onDispose { menu.closeAt(shown) } }
    ValueButton(name, label(selected)) { anchor ->
        shown = anchor
        menu.show(name, anchor, MenuWidth) {
            options.forEach { option -> WindowMenuChoice(label(option), option == selected) { onPick(option) } }
        }
    }
}

/** One of a few levels, each a card of its own with what it means. */
@Composable
internal fun ChoiceCard(label: String, detail: String, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    val colors = NyxTheme.colors
    val edge = colors.content.copy(alpha = if (colors.isDark) EDGE_ALPHA_DARK else EDGE_ALPHA_LIGHT)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ChoiceShape)
            .background(colors.content.copy(alpha = CARD_ALPHA))
            .border(if (selected) 2.dp else 1.dp, if (selected) colors.content else edge, ChoiceShape)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowText(label, detail, Modifier.weight(1f))
        Box(
            Modifier.size(18.dp).border(1.5.dp, if (selected) colors.content else edge, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Box(Modifier.size(8.dp).background(colors.content, CircleShape))
        }
    }
}
