package com.nyx.nyxchat.ui.settings.licences

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.ScreenTitle
import com.nyx.nyxchat.ui.components.ScrollTitleBar
import com.nyx.nyxchat.ui.components.rememberGone
import com.nyx.nyxchat.ui.components.rememberTitleFade
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.utils.readAsset
import com.nyx.nyxchat.utils.rememberPlatformContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val NOTICES_ASSET = "THIRD_PARTY_NOTICES.md"
private val VersionWidth = 72.dp
private val LicenceWidth = 112.dp
private val inlineMarkup = Regex("""\*\*(.+?)\*\*|`([^`]+)`|\[([^\]]+)]\(([^)\s]+)\)|<(https?://[^>\s]+)>""")

/** Settings, About, Licences: the third-party notices that ship with the app, as selectable text. */
@Composable
fun LicencesScreen(navigationHandler: NavigationHandler, modifier: Modifier = Modifier) {
    val context = rememberPlatformContext()
    val blocks by produceState(emptyList<LicenceBlock>()) {
        value = withContext(Dispatchers.IO) {
            shownLicenceBlocks(parseLicenceBlocks(readAsset(context, NOTICES_ASSET)))
        }
    }
    val title = stringResource(R.string.settings_about_licences)
    val list = rememberLazyListState()
    val fade = rememberTitleFade()
    val titleGone = fade.rememberGone(list)
    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { ScrollTitleBar(title, titleGone, navigationHandler::navigateUp) },
    ) { padding ->
        SelectionContainer(modifier = Modifier.padding(padding)) {
            LazyColumn(
                state = list,
                modifier = Modifier.padding(horizontal = Dimensions.contentPaddingHorizontal),
                contentPadding = PaddingValues(bottom = Dimensions.spacingMedium),
            ) {
                item { ScreenTitle(title = title, fade = fade, hasBack = true) }
                item { Spacer(modifier = Modifier.height(Dimensions.spacingMedium)) }
                item { LicenceBlockItem(LicenceBlock.Paragraph(stringResource(R.string.licences_intro))) }
                items(blocks) { block -> LicenceBlockItem(block) }
            }
        }
    }
}

@Composable
private fun LicenceBlockItem(block: LicenceBlock) {
    when (block) {
        is LicenceBlock.Heading -> InlineText(
            text = licenceHeadingRes(block.text)?.let { stringResource(it) } ?: block.text,
            style = when (block.level) {
                1 -> MaterialTheme.typography.titleLarge
                2 -> MaterialTheme.typography.titleMedium
                else -> MaterialTheme.typography.titleSmall
            },
            modifier = Modifier.padding(top = Dimensions.spacingLarge, bottom = Dimensions.spacingSmall),
        )
        is LicenceBlock.TableRow -> LicenceTableRow(block)
        is LicenceBlock.ListItem -> Row(
            horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
            modifier = Modifier.padding(bottom = Dimensions.spacingXSmall),
        ) {
            Text("•", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onBackground)
            InlineText(block.text, MaterialTheme.typography.bodySmall)
        }
        is LicenceBlock.Code -> Box(
            modifier = Modifier
                .padding(bottom = Dimensions.spacingSmall)
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(Dimensions.cornerRadiusMedium))
                .horizontalScroll(rememberScrollState())
                .padding(Dimensions.spacingSmall),
        ) {
            Text(
                text = block.text,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                softWrap = false,
            )
        }
        is LicenceBlock.Paragraph -> InlineText(
            text = block.text,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(bottom = Dimensions.spacingMedium),
        )
    }
}

@Composable
private fun LicenceTableRow(row: LicenceBlock.TableRow) {
    val color = if (row.isHeader) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onBackground
    val style = MaterialTheme.typography.bodySmall.let { if (row.isHeader) it.copy(fontWeight = FontWeight.SemiBold) else it }
    val cells = if (row.isHeader) row.cells.map { header -> licenceColumnRes(header)?.let { stringResource(it) } ?: header } else row.cells
    fun cell(index: Int) = cells.getOrElse(index) { "" }
    Column {
        Row(
            horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
            modifier = Modifier.padding(vertical = Dimensions.spacingXSmall),
        ) {
            InlineText(cell(0), style, Modifier.weight(1f), color)
            InlineText(cell(1), style, Modifier.width(VersionWidth), color)
            InlineText(cell(2), style, Modifier.width(LicenceWidth), color)
        }
        if (cell(3).isNotEmpty()) {
            InlineText(
                text = cell(3),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(bottom = Dimensions.spacingXSmall),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HorizontalDivider(
            thickness = Dimensions.borderWidthThin,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.DIVIDER_ALPHA),
        )
    }
}

@Composable
private fun InlineText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onBackground,
) {
    val linkColor = MaterialTheme.colorScheme.primary
    val annotated = remember(text, linkColor) { inlineAnnotated(text, linkColor) }
    Text(text = annotated, style = style, color = color, modifier = modifier)
}

/** `**bold**`, `` `code` `` and links of a block's text as spans; a link opens in the browser. */
internal fun inlineAnnotated(text: String, linkColor: Color): AnnotatedString = buildAnnotatedString {
    var last = 0
    for (match in inlineMarkup.findAll(text)) {
        append(text.substring(last, match.range.first))
        val (bold, code, label, url, autolink) = match.destructured
        when {
            bold.isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(bold) }
            code.isNotEmpty() -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(code) }
            else -> {
                val target = url.ifEmpty { autolink }
                val styles = TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
                withLink(LinkAnnotation.Url(target, styles)) { append(label.ifEmpty { autolink }) }
            }
        }
        last = match.range.last + 1
    }
    append(text.substring(last))
}
