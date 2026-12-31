package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.ui.components.BadgeCount
import com.nyx.nyxchat.ui.components.BottomNavItem
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme

/** The width of the rail with the line at its end. */
val WindowRailWidth = 77.dp

internal const val LINE_ALPHA = 0.1f
private const val RAIL_ALPHA = 0.03f
private const val PICKED_ALPHA = 0.1f
private const val HOVER_ALPHA = 0.08f
private val PillShape = RoundedCornerShape(16.dp)
private val LabelStyle = TextStyle(fontFamily = Inter, fontSize = 11.sp, lineHeight = 14.sp, textAlign = TextAlign.Center)

/**
 * The strip at the start of the window that changes what the window shows; Settings stands apart at the bottom.
 *
 * @param topInset the room of the window buttons that lie over the strip
 */
@Composable
fun WindowRail(selected: BottomNavItem, unread: Int, onSelect: (BottomNavItem) -> Unit, modifier: Modifier = Modifier, topInset: Dp = 0.dp) {
    val colors = NyxTheme.colors
    Row(modifier.width(WindowRailWidth).fillMaxHeight().background(colors.content.copy(alpha = RAIL_ALPHA))) {
        Column(
            modifier = Modifier.weight(1f).fillMaxHeight().selectableGroup().padding(top = topInset + 12.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RailItem(BottomNavItem.CHATS, selected, onSelect, unread)
            RailItem(BottomNavItem.CALLS, selected, onSelect)
            Spacer(Modifier.weight(1f))
            RailItem(BottomNavItem.SETTINGS, selected, onSelect)
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(colors.content.copy(alpha = LINE_ALPHA)))
    }
}

@Composable
private fun RailItem(item: BottomNavItem, selected: BottomNavItem, onSelect: (BottomNavItem) -> Unit, unread: Int = 0) {
    val colors = NyxTheme.colors
    val picked = item == selected
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val color = if (picked) colors.content else colors.contentHint
    val pill = when {
        picked -> PICKED_ALPHA
        hovered -> HOVER_ALPHA
        else -> 0f
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = picked, interactionSource = interaction, indication = null, role = Role.Tab) { onSelect(item) }
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(Modifier.size(48.dp, 32.dp).background(colors.content.copy(alpha = pill), PillShape), contentAlignment = Alignment.Center) {
            NyxIcon(
                glyph = if (picked) item.selectedIcon else item.unselectedIcon,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(22.dp),
            )
            if (unread > 0) {
                BadgeCount(
                    count = unread,
                    modifier = Modifier.align(Alignment.TopStart).offset(x = 25.dp, y = (-3).dp).wrapContentSize(Alignment.TopStart, unbounded = true),
                )
            }
        }
        Text(
            text = stringResource(item.titleResId),
            style = LabelStyle.copy(fontWeight = if (picked) FontWeight.Medium else FontWeight.Normal),
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
