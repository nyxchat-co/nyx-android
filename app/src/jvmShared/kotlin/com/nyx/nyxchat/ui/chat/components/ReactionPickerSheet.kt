package com.nyx.nyxchat.ui.chat.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.chat.ReactionFrecency
import com.nyx.nyxchat.domain.control.EmojiRules
import com.nyx.nyxchat.ui.chat.EmojiCatalog
import com.nyx.nyxchat.ui.chat.EmojiEntry
import com.nyx.nyxchat.ui.chat.EmojiGroup
import com.nyx.nyxchat.ui.chat.EmojiSection
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.focusablePopupProperties
import com.nyx.nyxchat.ui.components.glassFill
import com.nyx.nyxchat.ui.platform.screenHeight
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.utils.rememberPlatformContext
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.launch

/**
 * The full emoji picker of the message menu, in the glass sheet: a tab per group over a grid that
 * scrolls, the recent row first when there is one. [recent] is the emoji we sent most, so it agrees
 * with the quick bar. A pick is counted by the send, not by the picker, so a pick that ends in a
 * removal is not. A long press on an emoji with skin tones offers them.
 */
@Composable
internal fun ReactionPickerSheet(
    recent: List<String>,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    val context = rememberPlatformContext()
    val catalog by produceState<List<EmojiSection>?>(null) { value = EmojiCatalog.load(context) }
    val height = screenHeight() * SHEET_HEIGHT_FRACTION
    BottomSheetModal(
        title = stringResource(R.string.chat_reaction_more),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
        scrollable = false,
    ) {
        Box(modifier = Modifier.fillMaxWidth().height(height)) {
            catalog?.let { PickerBody(it, recent, onPick) }
        }
    }
}

@Composable
private fun PickerBody(catalog: List<EmojiSection>, recent: List<String>, onPick: (String) -> Unit) {
    val sections = remember(catalog) {
        val byBase = catalog.flatMap { it.entries }.associateBy { it.base }
        val recentEntries = recent.filter(EmojiRules::isValid).take(ReactionFrecency.RECENT_LIMIT).map { byBase[it] ?: EmojiEntry(it, emptyList()) }
        if (recentEntries.isEmpty()) catalog else listOf(EmojiSection(EmojiGroup.Recent, recentEntries)) + catalog
    }
    val headerIndexes = remember(sections) {
        var next = 0
        sections.map { section -> next.also { next += 1 + section.entries.size } }
    }
    val gridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val selected by remember(headerIndexes) {
        derivedStateOf { headerIndexes.indexOfLast { it <= gridState.firstVisibleItemIndex }.coerceAtLeast(0) }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = INSET)) {
            sections.forEachIndexed { index, section ->
                GroupTab(
                    group = section.group,
                    isSelected = index == selected,
                    onClick = { scope.launch { gridState.animateScrollToItem(headerIndexes[index]) } },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(COLUMNS),
            state = gridState,
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(horizontal = INSET),
        ) {
            sections.forEach { section ->
                item(key = "header_${section.group.name}", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        text = stringResource(section.group.title),
                        style = MaterialTheme.typography.labelMedium,
                        color = NyxTheme.colors.contentSecondary,
                        modifier = Modifier
                            .padding(top = Dimensions.paragraphGap, bottom = Dimensions.textGapTight)
                            .semantics { heading() },
                    )
                }
                items(section.entries.size, key = { "${section.group.name}_${section.entries[it].base}" }) { index ->
                    EmojiCell(section.entries[index], onPick)
                }
            }
        }
    }
}

@Composable
private fun GroupTab(group: EmojiGroup, isSelected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(group.title)
    val alpha by animateFloatAsState(if (isSelected) 1f else UNSELECTED_ALPHA, label = "tabAlpha")
    Box(
        modifier = modifier
            .height(Dimensions.minTouchTarget)
            .clickable(role = Role.Tab, onClick = onClick)
            .semantics {
                contentDescription = label
                selected = isSelected
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = group.icon,
            fontSize = TAB_EMOJI_SIZE,
            modifier = Modifier.alpha(alpha).clearAndSetSemantics {},
        )
        if (isSelected) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .width(TAB_UNDERLINE_WIDTH)
                    .height(2.dp)
                    .background(NyxTheme.colors.content, RoundedCornerShape(1.dp)),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EmojiCell(entry: EmojiEntry, onPick: (String) -> Unit) {
    var showTones by remember { mutableStateOf(false) }
    val label = stringResource(R.string.message_react_with, entry.base)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = Dimensions.minTouchTarget)
            .combinedClickable(
                onClickLabel = label,
                role = Role.Button,
                onLongClick = if (entry.variants.isEmpty()) null else ({ showTones = true }),
                onClick = { onPick(entry.base) },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = entry.base, fontSize = EMOJI_SIZE)
        if (showTones) {
            Popup(
                popupPositionProvider = remember { AboveAnchor },
                onDismissRequest = { showTones = false },
                properties = focusablePopupProperties(),
            ) {
                ToneCapsule(entry) {
                    showTones = false
                    onPick(it)
                }
            }
        }
    }
}

@Composable
private fun ToneCapsule(entry: EmojiEntry, onPick: (String) -> Unit) {
    val shape = RoundedCornerShape(percent = 50)
    Row(
        modifier = Modifier
            .glassFill(shape)
            .padding(horizontal = Dimensions.spacingXSmall),
    ) {
        (listOf(entry.base) + entry.variants).forEach { emoji ->
            val label = stringResource(R.string.message_react_with, emoji)
            Box(
                modifier = Modifier
                    .size(Dimensions.minTouchTarget)
                    .clickable(onClickLabel = label, role = Role.Button, onClick = { onPick(emoji) }),
                contentAlignment = Alignment.Center,
            ) {
                Text(text = emoji, fontSize = EMOJI_SIZE)
            }
        }
    }
}

private object AboveAnchor : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val x = (anchorBounds.center.x - popupContentSize.width / 2).coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
        val above = anchorBounds.top - popupContentSize.height
        return IntOffset(x, if (above >= 0) above else anchorBounds.bottom)
    }
}

private val INSET = 8.dp
private val EMOJI_SIZE = 28.sp
private val TAB_EMOJI_SIZE = 22.sp
private val TAB_UNDERLINE_WIDTH = 20.dp
private const val UNSELECTED_ALPHA = 0.4f
private const val COLUMNS = 8
private const val SHEET_HEIGHT_FRACTION = 0.55f
