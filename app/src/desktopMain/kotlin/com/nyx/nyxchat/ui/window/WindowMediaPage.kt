package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.LinkPreviewImageRef
import com.nyx.nyxchat.ui.chat.AttachmentAction
import com.nyx.nyxchat.ui.chat.LinkDetector
import com.nyx.nyxchat.ui.chat.components.AttachmentImage
import com.nyx.nyxchat.ui.chat.components.StatusLine
import com.nyx.nyxchat.ui.chat.components.TransferRing
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.media.LIST_LOAD_AHEAD
import com.nyx.nyxchat.ui.media.LinkEntry
import com.nyx.nyxchat.ui.media.LoadMoreEffect
import com.nyx.nyxchat.ui.media.MediaCell
import com.nyx.nyxchat.ui.media.MediaEntry
import com.nyx.nyxchat.ui.media.MediaPageUi
import com.nyx.nyxchat.ui.media.MediaTab
import com.nyx.nyxchat.ui.media.MediaTabs
import com.nyx.nyxchat.ui.media.TabBody
import com.nyx.nyxchat.ui.media.formatDate
import com.nyx.nyxchat.ui.platform.currentLocale
import com.nyx.nyxchat.ui.platform.formatFileSize
import com.nyx.nyxchat.ui.platform.monthYearPattern
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import com.nyx.nyxchat.utils.rememberPlatformContext
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DecimalStyle
import java.util.Locale

private val TileMin = 160.dp
private val TileGap = 8.dp
private val TileCorner = 12.dp
private val Side = 24.dp
private val CardCorner = 16.dp
private val IconTile = 42.dp
private val IconTileShape = RoundedCornerShape(12.dp)
private const val CARD_ALPHA = 0.05f
private const val ICON_TILE_ALPHA = 0.08f
private val TitleStyle = TextStyle(fontFamily = BricolageGrotesque, fontWeight = FontWeight.Normal, fontSize = 18.sp, lineHeight = 22.sp)
private val NameStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 18.sp)
private val MonthStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 18.sp)
private val RowTitleStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp)
private val RowMetaStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 19.sp)

/** The media, links and files of a chat as the pane shows them: the tabs in the header, and each list by month. */
@Composable
internal fun WindowMediaPage(page: MediaPageUi, alone: Boolean) {
    val state = page.state
    val colors = NyxTheme.colors
    Column(page.modifier.fillMaxSize().background(colors.background)) {
        // The pane already stands under the window buttons, so the header keeps no room for them
        HeaderBar(alone, 0.dp, spacing = 4.dp) {
            WindowIconButton(NyxIcons.ChevronLeft, stringResource(R.string.content_desc_back), page.onBack)
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.media_screen_title),
                    style = TitleStyle.copy(letterSpacing = tracked((-0.5).sp)),
                    color = colors.content,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                state.conversation?.let {
                    val name = if (it.isNoteToSelf) stringResource(R.string.note_to_self_title) else it.displayName
                    Text(text = name, style = NameStyle, color = colors.contentSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            MediaTabs(selected = state.tab, onSelect = page.onTabSelected, modifier = Modifier)
        }
        when (state.tab) {
            MediaTab.MEDIA -> TabBody(content = state.media, tab = MediaTab.MEDIA) {
                Grid(state.media.items, state.media.rowsRead, state.media.hasMore, page)
            }
            MediaTab.LINKS -> TabBody(content = state.links, tab = MediaTab.LINKS) {
                Cards(state.links.items, state.links.rowsRead, state.links.hasMore, { it.timestamp }, { it.id }, { page.onLoadMore(MediaTab.LINKS) }) { LinkRow(it, page) }
            }
            MediaTab.FILES -> TabBody(content = state.files, tab = MediaTab.FILES) {
                Cards(state.files.items, state.files.rowsRead, state.files.hasMore, { it.timestamp }, { it.item.id }, { page.onLoadMore(MediaTab.FILES) }) { FileRow(it, page) }
            }
        }
    }
}

/** [entries], newest first, under the month each is from. */
private fun <T> byMonth(entries: List<T>, timestamp: (T) -> Long): List<Pair<YearMonth, List<T>>> {
    val zone = ZoneId.systemDefault()
    return entries.groupBy { YearMonth.from(Instant.ofEpochMilli(timestamp(it)).atZone(zone)) }.toList()
}

/** [month] by its name, with the year when it is not this one. */
internal fun monthTitle(month: YearMonth, locale: Locale): String {
    val pattern = if (month.year == YearMonth.now().year) "LLLL" else monthYearPattern(locale)
    return DateTimeFormatter.ofPattern(pattern, locale).withDecimalStyle(DecimalStyle.of(locale)).format(month).replaceFirstChar { it.titlecase(locale) }
}

@Composable
private fun Month(month: YearMonth) {
    val locale = currentLocale()
    val text = remember(month, locale) { monthTitle(month, locale) }
    Text(
        text = text,
        style = MonthStyle,
        color = NyxTheme.colors.contentSecondary,
        modifier = Modifier.padding(top = 14.dp, bottom = 10.dp).semantics { heading() },
    )
}

@Composable
private fun Grid(entries: List<MediaEntry>, rowsRead: Int, hasMore: Boolean, page: MediaPageUi) {
    val state = rememberLazyGridState()
    val months = remember(entries) { byMonth(entries) { it.timestamp } }
    LoadMoreEffect(
        lastVisibleIndex = { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 },
        total = entries.size + months.size,
        rowsRead = rowsRead,
        hasMore = hasMore,
        threshold = LIST_LOAD_AHEAD * 2,
        onLoadMore = { page.onLoadMore(MediaTab.MEDIA) },
    )
    LazyVerticalGrid(
        columns = GridCells.Adaptive(TileMin),
        state = state,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = Side, top = 8.dp, end = Side, bottom = Side),
        horizontalArrangement = Arrangement.spacedBy(TileGap),
        verticalArrangement = Arrangement.spacedBy(TileGap),
    ) {
        months.forEach { (month, inMonth) ->
            item(key = month.toString(), span = { GridItemSpan(maxLineSpan) }) { Month(month) }
            items(inMonth, key = { it.item.id }) { MediaCell(it, page.onAttachmentAction, TileCorner) }
        }
    }
}

/** A list in one rounded card per month, with a hairline between its rows. */
@Composable
private fun <T> Cards(
    entries: List<T>,
    rowsRead: Int,
    hasMore: Boolean,
    timestamp: (T) -> Long,
    key: (T) -> String,
    onLoadMore: () -> Unit,
    row: @Composable (T) -> Unit,
) {
    val state = rememberLazyListState()
    val months = remember(entries) { byMonth(entries, timestamp) }
    LoadMoreEffect(
        lastVisibleIndex = { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 },
        total = entries.size + months.size,
        rowsRead = rowsRead,
        hasMore = hasMore,
        threshold = LIST_LOAD_AHEAD,
        onLoadMore = onLoadMore,
    )
    val colors = NyxTheme.colors
    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = Side, top = 8.dp, end = Side, bottom = Side),
    ) {
        months.forEach { (month, inMonth) ->
            item(key = month.toString()) { Month(month) }
            itemsIndexed(inMonth, key = { _, entry -> key(entry) }) { index, entry ->
                val top = if (index == 0) CardCorner else 0.dp
                val bottom = if (index == inMonth.lastIndex) CardCorner else 0.dp
                Column(Modifier.clip(RoundedCornerShape(top, top, bottom, bottom)).background(colors.content.copy(alpha = CARD_ALPHA))) {
                    if (index > 0) Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(1.dp).background(colors.content.copy(alpha = LINE_ALPHA)))
                    row(entry)
                }
            }
        }
    }
}

@Composable
private fun CardRow(glyph: NyxGlyph, modifier: Modifier, picture: (@Composable () -> Unit)? = null, text: @Composable () -> Unit, end: @Composable RowScope.() -> Unit) {
    val colors = NyxTheme.colors
    Row(
        modifier = modifier.fillMaxWidth().padding(start = 16.dp, top = 10.dp, end = 8.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(IconTile).clip(IconTileShape).background(colors.content.copy(alpha = ICON_TILE_ALPHA)), contentAlignment = Alignment.Center) {
            if (picture != null) picture() else NyxIcon(glyph = glyph, contentDescription = null, tint = colors.content, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) { text() }
        end()
    }
}

@Composable
private fun RowText(text: String, style: TextStyle = RowMetaStyle, maxLines: Int = 1) {
    val colors = NyxTheme.colors
    val color = if (style === RowTitleStyle) colors.content else colors.contentSecondary
    Text(text = text, style = style, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun LinkRow(entry: LinkEntry, page: MediaPageUi) {
    val address = remember(entry.shown) { LinkDetector.displayUrl(entry.shown).first }
    CardRow(
        glyph = NyxIcons.Link,
        modifier = Modifier.combinedClickable(
            onClickLabel = stringResource(R.string.media_action_open_link),
            role = Role.Button,
            onLongClickLabel = stringResource(R.string.media_action_copy_link),
            onLongClick = { page.onCopyLink(entry.url) },
            onClick = { page.onLinkClick(entry.url) },
        ),
        picture = if (entry.hasThumb) {
            // Asked by the message id alone, as the chat's card does: the bytes reach only the isolated decoder
            { AttachmentImage(model = LinkPreviewImageRef(entry.messageId), contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        } else {
            null
        },
        text = {
            RowText(entry.title ?: address, RowTitleStyle, maxLines = 2)
            entry.description?.let { RowText(it, maxLines = 2) }
            RowText(stringResource(R.string.media_link_meta, entry.host, formatDate(entry.timestamp)))
        },
        end = { WindowIconButton(NyxIcons.Copy, stringResource(R.string.media_action_copy_link), { page.onCopyLink(entry.url) }, iconSize = 20.dp) },
    )
}

@Composable
private fun FileRow(entry: MediaEntry, page: MediaPageUi) {
    val item = entry.item
    val download = AttachmentAction.DOWNLOAD in item.actions
    val export = AttachmentAction.EXPORT in item.actions
    val tapLabel = when {
        download -> stringResource(R.string.attachment_action_download)
        export -> stringResource(R.string.chat_more_options)
        else -> null
    }
    CardRow(
        glyph = NyxIcons.FileDescription,
        modifier = if (tapLabel != null) {
            Modifier.combinedClickable(onClickLabel = tapLabel, role = Role.Button) { page.onFileClick(item) }
        } else {
            Modifier
        },
        text = {
            RowText(item.name ?: stringResource(R.string.attachment_preview_file), RowTitleStyle, maxLines = 2)
            RowText(stringResource(R.string.media_file_meta, formatFileSize(rememberPlatformContext(), item.size), formatDate(entry.timestamp)))
            StatusLine(status = item.status, kind = item.claimedKind, onBubble = NyxTheme.colors.content)
        },
        end = {
            when {
                item.progress != null -> TransferRing(
                    progress = item.progress,
                    onBubble = NyxTheme.colors.content,
                    onCancel = if (AttachmentAction.CANCEL_DOWNLOAD in item.actions) {
                        { page.onAttachmentAction(item, AttachmentAction.CANCEL_DOWNLOAD) }
                    } else {
                        null
                    },
                )
                download -> WindowIconButton(NyxIcons.Download, tapLabel.orEmpty(), { page.onAttachmentAction(item, AttachmentAction.DOWNLOAD) }, iconSize = 20.dp)
                export -> WindowIconButton(NyxIcons.DotsVertical, tapLabel.orEmpty(), { page.onFileClick(item) }, iconSize = 20.dp)
            }
        },
    )
}
