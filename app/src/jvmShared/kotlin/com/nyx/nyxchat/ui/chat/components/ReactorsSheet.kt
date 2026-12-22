package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.glassFill
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import dev.chrisbanes.haze.HazeState

/** One line of [ReactorsSheet]: who reacted, and with what. [name] is already resolved ("You" for our own). */
internal data class ReactorLine(val name: String, val emoji: String, val own: Boolean) {
    // Names a person in a chat
    override fun toString(): String = "ReactorLine(redacted)"
}

/** A tab of the sheet: the reactors of one [emoji], or of all of them when it is null. */
internal data class ReactorTab(val emoji: String?, val lines: List<ReactorLine>)

/**
 * The tabs for [lines], which come in the order the people reacted: "All" first, then one for each
 * emoji, the most held first and among equals in the order they were first used, like the chips.
 */
internal fun reactorTabsOf(lines: List<ReactorLine>): List<ReactorTab> {
    val byEmoji = lines.groupBy { it.emoji }.map { (emoji, held) -> ReactorTab(emoji, held) }
    return listOf(ReactorTab(null, lines)) + byEmoji.sortedByDescending { it.lines.size }
}

/**
 * Who reacted to a message with what, for a group: tabs for all and for each emoji with their
 * counts, and under them a line for each reactor. A tap on our own line takes our reaction back.
 * A chat of two has no such sheet, as it is obvious.
 *
 * @param initialTab the emoji whose tab opens first; "All" when null or when nobody holds it.
 */
@Composable
internal fun ReactorsSheet(
    lines: List<ReactorLine>,
    initialTab: String?,
    onRemoveOwn: (emoji: String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    LaunchedEffect(lines.isEmpty()) { if (lines.isEmpty()) onDismiss() }
    val tabs = remember(lines) { reactorTabsOf(lines) }
    var chosen by rememberSaveable(initialTab) { mutableStateOf(initialTab) }
    val tab = tabs.firstOrNull { it.emoji == chosen } ?: tabs.first()
    BottomSheetModal(
        title = stringResource(R.string.message_reactors_title),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            tabs.forEach { entry ->
                val title = if (entry.emoji == null) {
                    stringResource(R.string.reactors_tab_all, entry.lines.size)
                } else {
                    "${entry.emoji} ${entry.lines.size}"
                }
                val shape = RoundedCornerShape(50)
                Box(
                    modifier = Modifier
                        .heightIn(min = Dimensions.minTouchTarget)
                        .then(if (entry === tab) Modifier.glassFill(shape) else Modifier)
                        .clickable(role = Role.Tab) { chosen = entry.emoji }
                        .semantics { selected = entry === tab }
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = title, fontFamily = Inter, fontSize = 16.sp, color = NyxTheme.colors.content, maxLines = 1)
                }
            }
        }
        tab.lines.forEach { line ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .sizeIn(minHeight = Dimensions.minTouchTarget)
                    .then(
                        if (line.own) {
                            Modifier.clickable(onClickLabel = stringResource(R.string.message_react_remove), role = Role.Button) { onRemoveOwn(line.emoji) }
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = 20.dp)
                    .semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = line.emoji, fontSize = 24.sp, maxLines = 1, overflow = TextOverflow.Clip)
                Text(
                    text = line.name,
                    fontFamily = Inter,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                    color = NyxTheme.colors.content,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
