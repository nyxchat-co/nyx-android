package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.call.CallLogRow
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.model.canBeCalled
import com.nyx.nyxchat.ui.call.callOutcomeGlyph
import com.nyx.nyxchat.ui.call.callOutcomeTextRes
import com.nyx.nyxchat.ui.call.rememberCallStarter
import com.nyx.nyxchat.ui.calls.CallDay
import com.nyx.nyxchat.ui.calls.CallInfoUiState
import com.nyx.nyxchat.ui.calls.CallInfoViewModel
import com.nyx.nyxchat.ui.calls.CallsViewModel
import com.nyx.nyxchat.ui.calls.groupByDay
import com.nyx.nyxchat.ui.chat.ChatCallViewModel
import com.nyx.nyxchat.ui.chat.components.text
import com.nyx.nyxchat.ui.chat.isCallable
import com.nyx.nyxchat.ui.components.AvatarImage
import com.nyx.nyxchat.ui.components.ScrollbarOverlay
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.currentLocale
import com.nyx.nyxchat.ui.platform.formatTimeOfDay
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import com.nyx.nyxchat.utils.rememberPlatformContext
import java.time.ZoneId

private val PageWidth = 460.dp
private val AvatarSize = 96.dp
private val CardShape = RoundedCornerShape(16.dp)
private const val OFF_ALPHA = 0.4f
private val TileText = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp, textAlign = TextAlign.Center)
private val LabelText = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp)
private val DetailText = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 20.sp)

/**
 * The calls with one contact, on the right side of the window. It shows only a contact that [log] lists, which leaves out
 * hidden chats: for any other it draws nothing and calls [onGone].
 *
 * @param onBack the way back to the list where this page fills the window, null where the list is beside it
 */
@Composable
fun CallInfoPane(
    viewModel: CallInfoViewModel,
    log: CallsViewModel,
    callViewModel: ChatCallViewModel,
    onChat: (conversationId: String) -> Unit,
    onGone: () -> Unit,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val logState by log.uiState.collectAsStateWithLifecycle()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val listed = logState.rows.any { it.conversationId == viewModel.conversationId }
    val gone = logState.isLoaded && !listed
    LaunchedEffect(gone) { if (gone) onGone() }

    Box(modifier.fillMaxSize()) {
        if (listed && state.isLoaded) Page(viewModel.conversationId, state, callViewModel, onChat)
        if (onBack != null) WindowIconButton(NyxIcons.ChevronLeft, stringResource(R.string.chat_back), onBack, Modifier.padding(8.dp))
    }
}

@Composable
private fun Page(conversationId: String, state: CallInfoUiState, callViewModel: ChatCallViewModel, onChat: (String) -> Unit) {
    val listed by callViewModel.listed.collectAsStateWithLifecycle()
    val tor by callViewModel.tor.collectAsStateWithLifecycle()
    val startCall = rememberCallStarter(callViewModel)
    val contact = state.contact
    val ownDid = contact?.participants?.firstOrNull { it.isCurrentUser }?.userId
    val mailbox by produceState(false, ownDid) { value = callViewModel.isMailbox(ownDid) }
    // What the header of the chat with this contact offers
    val entry = callViewModel.entry(contact?.canBeCalled() == true, listed, tor, mailbox)
    val name = contact?.displayName ?: stringResource(R.string.chat_unknown_user)
    val locale = currentLocale()
    val today = rememberToday()
    val days = remember(state.calls, locale, today) { groupByDay(state.calls, System.currentTimeMillis(), ZoneId.systemDefault(), locale) }
    val list = rememberLazyListState()

    ScrollbarOverlay(list, Modifier.fillMaxSize()) {
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 24.dp, top = 72.dp, end = 24.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item(key = "avatar") {
                AvatarImage(name = name, seed = conversationId, avatar = contact?.avatarRef, size = AvatarSize, cornerRadius = AvatarSize / 2)
            }
            item(key = "name") {
                Text(
                    text = name,
                    fontFamily = BricolageGrotesque,
                    fontWeight = FontWeight.Normal,
                    fontSize = 28.sp,
                    lineHeight = 34.sp,
                    letterSpacing = tracked((-1.4).sp),
                    color = NyxTheme.colors.content,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(max = PageWidth).semantics { heading() },
                )
            }
            item(key = "tiles") {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val callable = entry.isCallable()
                    Tile(NyxIcons.MessageCircle, stringResource(R.string.chat_menu_action_chat), { onChat(conversationId) })
                    Tile(NyxIcons.Phone, stringResource(R.string.call_voice_call), { startCall(conversationId, CallMedia.AUDIO, entry) }, callable)
                    Tile(NyxIcons.Video, stringResource(R.string.call_video_call), { startCall(conversationId, CallMedia.VIDEO, entry) }, callable)
                }
            }
            items(days, key = { "day_" + it.rows.first().callId }) { DayCard(it) }
        }
    }
}

@Composable
private fun Tile(icon: NyxGlyph, label: String, onClick: () -> Unit, enabled: Boolean = true) {
    val content = NyxTheme.colors.content
    Column(
        modifier = Modifier
            .width(104.dp)
            .clip(CardShape)
            .background(content.copy(alpha = FIELD_ALPHA))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else OFF_ALPHA)
            .padding(top = 14.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        NyxIcon(glyph = icon, contentDescription = null, tint = content, modifier = Modifier.size(22.dp))
        Text(text = label, style = TileText, color = content, maxLines = 2)
    }
}

@Composable
private fun DayCard(day: CallDay) {
    val colors = NyxTheme.colors
    Column(Modifier.widthIn(max = PageWidth).fillMaxWidth().clip(CardShape).background(colors.content.copy(alpha = FIELD_ALPHA))) {
        Text(
            text = day.label.text(),
            style = SectionText,
            color = colors.contentSecondary,
            modifier = Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 10.dp).semantics { heading() },
        )
        day.rows.forEach { row ->
            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.content.copy(alpha = LINE_ALPHA)))
            CallLine(row)
        }
    }
}

@Composable
private fun CallLine(row: CallLogRow) {
    val colors = NyxTheme.colors
    val context = rememberPlatformContext()
    Row(
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NyxIcon(glyph = callOutcomeGlyph(row.direction, row.outcome), contentDescription = null, tint = colors.content, modifier = Modifier.size(18.dp))
        Text(text = kind(row), style = LabelText, color = colors.content, modifier = Modifier.weight(1f))
        row.durationMs?.let { Text(text = talkTime(it), style = DetailText, color = colors.contentSecondary) }
        Text(
            text = formatTimeOfDay(context, row.startedAtMs),
            style = DetailText,
            color = colors.contentSecondary,
            textAlign = TextAlign.End,
            modifier = Modifier.widthIn(min = 44.dp),
        )
    }
}

/** What the call was: its direction or how it ended, and that it had video. */
@Composable
private fun kind(row: CallLogRow): String {
    val outcome = callOutcomeTextRes(row.direction, row.outcome)
    return when {
        row.media != CallMedia.VIDEO -> stringResource(outcome)
        outcome == R.string.call_log_incoming -> stringResource(R.string.call_incoming_video)
        outcome == R.string.call_log_outgoing -> stringResource(R.string.desktop_call_outgoing_video)
        else -> "${stringResource(outcome)}, ${stringResource(R.string.call_log_video)}"
    }
}

/** Whole minutes, or seconds for a call shorter than one. */
@Composable
private fun talkTime(durationMs: Long): String {
    val seconds = (durationMs / 1000).toInt()
    return if (seconds < 60) stringResource(R.string.desktop_call_seconds, seconds) else stringResource(R.string.desktop_call_minutes, seconds / 60)
}
