package com.nyx.nyxchat.ui.qrgenerate

import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.backup.PhraseClipboard
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.modal.GlobalModalManager
import com.nyx.nyxchat.ui.modal.rememberGlobalModalManager
import com.nyx.nyxchat.ui.platform.shareText
import com.nyx.nyxchat.ui.qrscan.CodeEntryHost
import com.nyx.nyxchat.ui.security.MaxBrightness
import com.nyx.nyxchat.ui.security.ProtectedSurface
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import com.nyx.nyxchat.utils.rememberPlatformContext

/**
 * QR code generation section that fits within the NewContactScreen.
 */
@Composable
fun QrGenerateSection(
    modifier: Modifier = Modifier,
    viewModel: QrGenerateViewModel = hiltViewModel(),
    freeNote: FreeAccountNoteViewModel = hiltViewModel(),
    globalModalManager: GlobalModalManager = rememberGlobalModalManager(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val knownFree by freeNote.knownFree.collectAsStateWithLifecycle()
    val context = rememberPlatformContext()
    val notifier = LocalInAppNotifier.current
    var showCodeEntry by remember { mutableStateOf(false) }
    ProtectedSurface()
    MaxBrightness()

    CodeEntryHost(visible = showCodeEntry, onClose = { showCodeEntry = false })

    // The link was marked as exported: hand it to the share sheet once
    LaunchedEffect(uiState.linkToShare) {
        val link = uiState.linkToShare ?: return@LaunchedEffect
        shareText(context, context.getString(R.string.invite_link_share_text, link))
        viewModel.onLinkShareHandled()
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Dimensions.qrSquareHorizontalPadding, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.qr_generate_title),
                fontSize = 24.sp,
                fontFamily = BricolageGrotesque,
                fontWeight = FontWeight.Normal,
                color = NyxTheme.colors.content,
                letterSpacing = tracked((-1.2).sp),
                textAlign = TextAlign.Center,
            )

            Text(
                text = stringResource(R.string.qr_generate_subtitle),
                fontSize = 16.sp,
                fontFamily = Inter,
                fontWeight = FontWeight.Normal,
                color = NyxTheme.colors.contentSecondary,
                textAlign = TextAlign.Center,
            )
        }

        // A square as wide as the column allows (at most 380dp): a fixed 400dp height on a narrower
        // phone left empty bands above and below the code and pushed the buttons off screen
        Box(
            modifier = Modifier
                .widthIn(max = Dimensions.qrSquareMaxWidth)
                .fillMaxWidth()
                .aspectRatio(1f),
            contentAlignment = Alignment.Center,
        ) {
            when {
                uiState.shouldShowLoading -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(
                            color = NyxTheme.colors.content,
                            modifier = Modifier.size(48.dp),
                        )
                        Text(
                            text = stringResource(if (uiState.isConnecting) R.string.connection_strip_connecting else R.string.qr_generate_generating),
                            color = NyxTheme.colors.contentSecondary,
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                uiState.shouldShowQrCode -> {
                    uiState.qrCodeBitmap?.let { bitmap ->
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = stringResource(R.string.content_desc_qr_code_image),
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(Dimensions.qrSquareCornerRadius))
                                .background(NyxTheme.colors.paper)
                                .padding(Dimensions.spacingSmall),
                            contentScale = ContentScale.Fit,
                            filterQuality = FilterQuality.None,
                        )
                    }
                }
                uiState.shouldShowError -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.qr_generate_error_title),
                            color = NyxTheme.colors.content,
                            fontSize = 16.sp,
                            textAlign = TextAlign.Center,
                        )
                        TextButton(onClick = viewModel::onRefreshCode) {
                            Text(
                                text = stringResource(R.string.qr_generate_retry),
                                color = NyxTheme.colors.content,
                            )
                        }
                    }
                }
            }
        }

        if (uiState.shouldShowQrCode) {
            WordCodeBox(
                words = uiState.wordCode,
                isGenerating = uiState.isGeneratingCode,
                failed = uiState.codeFailed,
                limited = uiState.codeLimited,
                onCopy = {
                    PhraseClipboard.copy(context, uiState.wordCode)
                    notifier.success(R.string.backup_phrase_copied)
                },
            )
            // The one-time note and the way to a fresh code share a line
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.qr_generate_valid_for),
                    fontSize = 14.sp,
                    color = NyxTheme.colors.contentSecondary,
                    textAlign = TextAlign.Center,
                )
                Box(
                    modifier = Modifier
                        .size(Dimensions.minTouchTarget)
                        .clip(CircleShape)
                        .clickable(enabled = !uiState.isGeneratingCode, role = Role.Button, onClick = viewModel::onRefreshCode),
                    contentAlignment = Alignment.Center,
                ) {
                    NyxIcon(
                        glyph = NyxIcons.Refresh,
                        contentDescription = stringResource(R.string.content_desc_refresh_button),
                        tint = NyxTheme.colors.content,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            if (knownFree) {
                Text(
                    text = stringResource(R.string.qr_generate_free_note),
                    fontSize = 14.sp,
                    color = NyxTheme.colors.contentSecondary,
                    textAlign = TextAlign.Center,
                )
            }
            Row(
                modifier = Modifier.widthIn(max = Dimensions.qrSquareMaxWidth).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassButton(
                    text = stringResource(R.string.qr_generate_share_link),
                    onClick = viewModel::onShareLink,
                    modifier = Modifier.weight(1f),
                    fillMaxWidth = true,
                    enabled = !uiState.isPreparingShare,
                    icon = null,
                    size = ButtonSize.Medium,
                    fitOneLine = true,
                )
                FlatButton(
                    text = stringResource(R.string.word_code_enter),
                    onClick = { showCodeEntry = true },
                    modifier = Modifier.weight(1f),
                    fillMaxWidth = true,
                    size = ButtonSize.Medium,
                    fitOneLine = true,
                )
            }
        }
    }
}

/**
 * The one-time word code under the QR code: eight words in two rows inside a box that copies them when tapped. It is a
 * second invite of its own, so a scan of the QR code never uses it up.
 */
@Composable
private fun WordCodeBox(words: List<String>, isGenerating: Boolean, failed: Boolean, limited: Boolean, onCopy: () -> Unit) {
    val shape = RoundedCornerShape(Dimensions.cornerRadiusLarge)
    Box(
        modifier = Modifier
            .widthIn(max = Dimensions.qrSquareMaxWidth)
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SURFACE_ALPHA))
            .border(Dimensions.borderWidthThin, MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.BORDER_ALPHA), shape)
            .clickable(
                enabled = words.isNotEmpty(),
                onClickLabel = stringResource(R.string.message_action_copy),
                role = Role.Button,
                onClick = onCopy,
            )
            .padding(Dimensions.paddingSmall),
        contentAlignment = Alignment.Center,
    ) {
        when {
            isGenerating -> CircularProgressIndicator(color = NyxTheme.colors.content, modifier = Modifier.size(24.dp))
            words.isNotEmpty() -> {
                val spoken = stringResource(R.string.word_code_words_a11y, words.joinToString(" "))
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val measurer = rememberTextMeasurer()
                    val cellPx = with(LocalDensity.current) { (maxWidth / WORDS_PER_ROW).toPx() }
                    val wordStyle = TextStyle(fontFamily = BricolageGrotesque, fontWeight = FontWeight.Normal)
                    // One size for every word: the largest at which the longest still fits its cell
                    val wordSize = remember(words, cellPx) { fittingWordSize(words, cellPx, measurer, wordStyle) }
                    Column(
                        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = spoken },
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        words.chunked(WORDS_PER_ROW).forEach { row ->
                            Row(modifier = Modifier.fillMaxWidth()) {
                                row.forEach { word ->
                                    Text(
                                        text = word,
                                        modifier = Modifier.weight(1f),
                                        fontSize = wordSize,
                                        fontFamily = BricolageGrotesque,
                                        fontWeight = FontWeight.Normal,
                                        color = NyxTheme.colors.content,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            limited -> CodeNote(R.string.word_code_limit)
            failed -> CodeNote(R.string.word_code_unavailable)
        }
    }
}

private fun fittingWordSize(words: List<String>, cellPx: Float, measurer: TextMeasurer, style: TextStyle): TextUnit {
    var size = WORD_MAX_SP
    while (size > WORD_MIN_SP && words.any { measurer.measure(it, style.copy(fontSize = size.sp), softWrap = false, maxLines = 1).size.width > cellPx }) {
        size -= WORD_STEP_SP
    }
    return size.sp
}

@Composable
private fun CodeNote(@StringRes text: Int) {
    Text(
        text = stringResource(text),
        fontSize = 14.sp,
        fontFamily = Inter,
        color = NyxTheme.colors.errorText,
        textAlign = TextAlign.Center,
    )
}

private const val WORDS_PER_ROW = 4
private const val WORD_MAX_SP = 18f
private const val WORD_MIN_SP = 10f
private const val WORD_STEP_SP = 0.5f
