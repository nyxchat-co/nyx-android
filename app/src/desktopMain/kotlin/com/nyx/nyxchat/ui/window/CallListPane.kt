package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.call.CallLogRow
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.ui.call.callMediaText
import com.nyx.nyxchat.ui.call.callOutcomeGlyph
import com.nyx.nyxchat.ui.call.callOutcomeTextRes
import com.nyx.nyxchat.ui.call.rememberCallStarter
import com.nyx.nyxchat.ui.calls.CallsDialog
import com.nyx.nyxchat.ui.calls.CallsViewModel
import com.nyx.nyxchat.ui.calls.groupByDay
import com.nyx.nyxchat.ui.chat.ChatCallEntry
import com.nyx.nyxchat.ui.chat.ChatCallViewModel
import com.nyx.nyxchat.ui.chat.components.text
import com.nyx.nyxchat.ui.components.AvatarImage
import com.nyx.nyxchat.ui.components.DeleteConfirmationModal
import com.nyx.nyxchat.ui.components.DeleteConfirmationType
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.currentLocale
import com.nyx.nyxchat.ui.platform.formatTimeOfDay
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import com.nyx.nyxchat.utils.rememberPlatformContext
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.ZoneId

private val AvatarSize = 42.dp
private val AvatarCorner = 13.dp
private val LineStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 20.sp)

/**
 * The call log at the start of the window.
 *
 * @param openContactId the contact whose calls are on the right
 * @param onOpen shows the calls of a contact on the right
 */
@Composable
fun CallListPane(
    openContactId: String?,
    viewModel: CallsViewModel,
    callViewModel: ChatCallViewModel,
    onOpen: (conversationId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val listed by callViewModel.listed.collectAsStateWithLifecycle()
    val tor by callViewModel.tor.collectAsStateWithLifecycle()
    val startCall = rememberCallStarter(callViewModel)
    val menu = LocalWindowMenu.current
    // A contact has one page and may have several rows: the one that was clicked is marked
    var clicked by remember { mutableStateOf<String?>(null) }
    val ofOpen = state.rows.filter { it.conversationId == openContactId }
    val marked = ofOpen.firstOrNull { it.callId == clicked } ?: ofOpen.firstOrNull()
    LaunchedEffect(state.rows.map { it.callId }) { menu.closeRowMenu() }

    Column(modifier.fillMaxSize()) {
        Header(showMore = state.rows.isNotEmpty(), onClearLog = viewModel::onClearLogClicked)
        if (state.rows.isNotEmpty()) {
            val locale = currentLocale()
            val today = rememberToday()
            val days = remember(state.rows, locale, today) { groupByDay(state.rows, System.currentTimeMillis(), ZoneId.systemDefault(), locale) }
            RowList {
                days.forEach { day ->
                    item(key = "day_" + day.rows.first().callId) { SectionHeading(day.label.text()) }
                    items(day.rows, key = { "call_" + it.callId }) { row ->
                        val entry = callViewModel.entry(row.canCall, listed, tor)
                        CallRow(
                            row = row,
                            marked = row.callId == marked?.callId,
                            entry = entry,
                            onClick = {
                                clicked = row.callId
                                onOpen(row.conversationId)
                            },
                            onCallBack = { startCall(row.conversationId, row.media, entry) },
                            onDelete = {
                                viewModel.onToggle(row.callId)
                                viewModel.onDeleteSelectedClicked()
                            },
                        )
                    }
                }
            }
        } else if (state.isLoaded) {
            NoCalls()
        }
    }

    // The view model outlives this list: an open question must not wait for the next visit
    DisposableEffect(viewModel) {
        onDispose {
            viewModel.onDialogDismissed()
            viewModel.onExitSelection()
        }
    }

    val clearing = state.dialog == CallsDialog.CLEAR_LOG
    DeleteConfirmationModal(
        isVisible = state.dialog != null,
        itemType = DeleteConfirmationType.CHAT,
        onDeleteConfirmed = { viewModel.onDialogConfirmed() },
        // A call is picked here only to be deleted, so a question that is dismissed drops the pick
        onDismiss = {
            viewModel.onDialogDismissed()
            viewModel.onExitSelection()
        },
        hazeState = menu.haze,
        title = if (clearing) stringResource(R.string.calls_clear_log_confirm_title) else null,
        message = if (clearing) stringResource(R.string.calls_clear_log_confirm_body) else pluralStringResource(R.plurals.calls_delete_selected_confirm, 1, 1),
    )
}

/** The day it is, followed past midnight: a list names its days by it. */
@Composable
internal fun rememberToday(now: () -> LocalDate = LocalDate::now): LocalDate {
    val today by produceState(now()) {
        while (true) {
            // Looked at again and again, as a sleeping computer stops the wait
            delay(DAY_CHECK_MS)
            value = now()
        }
    }
    return today
}

private const val DAY_CHECK_MS = 30_000L

@Composable
private fun Header(showMore: Boolean, onClearLog: () -> Unit) {
    val menu = LocalWindowMenu.current
    var bounds by remember { mutableStateOf(Rect.Zero) }
    val more = stringResource(R.string.chat_more_options)
    Row(Modifier.fillMaxWidth().padding(start = 18.dp, top = 10.dp, end = 10.dp).heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = stringResource(R.string.calls_title),
            fontFamily = BricolageGrotesque,
            fontWeight = FontWeight.Normal,
            fontSize = 26.sp,
            letterSpacing = tracked((-1.3).sp),
            color = NyxTheme.colors.content,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        if (showMore) {
            WindowIconButton(
                icon = NyxIcons.DotsVertical,
                label = more,
                onClick = {
                    menu.show(more, MenuAnchor(bounds, ButtonCorner), width = 208.dp) {
                        WindowMenuItem(NyxIcons.Trash, stringResource(R.string.calls_clear_log), onClearLog, destructive = true)
                    }
                },
                modifier = Modifier.onGloballyPositioned { bounds = it.boundsInRoot() },
            )
        }
    }
}

@Composable
private fun CallRow(
    row: CallLogRow,
    marked: Boolean,
    entry: ChatCallEntry,
    onClick: () -> Unit,
    onCallBack: () -> Unit,
    onDelete: () -> Unit,
) {
    val menu = LocalWindowMenu.current
    val context = rememberPlatformContext()
    val name = row.name ?: stringResource(R.string.chat_unknown_user)
    val outcome = callOutcomeTextRes(row.direction, row.outcome)
    val color = if (outcome == R.string.call_log_missed) NyxTheme.colors.errorTextSoft else NyxTheme.colors.contentSecondary
    ListRow(
        highlighted = marked,
        onClick = onClick,
        padding = PaddingValues(start = 10.dp, top = 10.dp, bottom = 10.dp),
        onMenu = { anchor, at ->
            menu.show(name, anchor, width = 208.dp, at = at) {
                WindowMenuItem(NyxIcons.Trash, stringResource(R.string.chat_menu_action_delete), onDelete, destructive = true)
            }
        },
    ) {
        AvatarImage(name = name, seed = row.conversationId, avatar = row.avatar, size = AvatarSize, cornerRadius = AvatarCorner)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            RowTitle(name)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                NyxIcon(glyph = callOutcomeGlyph(row.direction, row.outcome), contentDescription = null, tint = color, modifier = Modifier.size(15.dp))
                Text(
                    text = "${stringResource(outcome)}, ${formatTimeOfDay(context, row.startedAtMs)}",
                    style = LineStyle,
                    color = color,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (entry != ChatCallEntry.Hidden) {
            WindowIconButton(
                icon = if (row.media == CallMedia.VIDEO) NyxIcons.Video else NyxIcons.Phone,
                label = callMediaText(row.media),
                onClick = onCallBack,
                iconSize = 20.dp,
            )
        }
    }
}

@Composable
private fun NoCalls() {
    val colors = NyxTheme.colors
    Column(
        modifier = Modifier.fillMaxSize().padding(start = 28.dp, end = 28.dp, bottom = 120.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
    ) {
        NyxIcon(glyph = NyxIcons.PhoneOff, contentDescription = null, tint = colors.content, modifier = Modifier.size(32.dp))
        Text(
            text = stringResource(R.string.call_empty_title),
            fontFamily = BricolageGrotesque,
            fontWeight = FontWeight.Normal,
            fontSize = 20.sp,
            lineHeight = 26.sp,
            letterSpacing = tracked((-0.5).sp),
            color = colors.content,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 10.dp).semantics { heading() },
        )
        Text(text = stringResource(R.string.call_empty_subtitle), style = LineStyle, color = colors.contentSecondary, textAlign = TextAlign.Center)
    }
}
