package com.nyx.nyxchat.ui.calls

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.call.CallLogRow
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.call.callDurationText
import com.nyx.nyxchat.ui.call.callOutcomeGlyph
import com.nyx.nyxchat.ui.call.callOutcomeText
import com.nyx.nyxchat.ui.call.rememberCallStarter
import com.nyx.nyxchat.ui.chat.ChatCallViewModel
import com.nyx.nyxchat.ui.chat.components.text
import com.nyx.nyxchat.ui.chat.isCallable
import com.nyx.nyxchat.ui.components.AvatarImage
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.ChatMenuItem
import com.nyx.nyxchat.ui.components.DeleteConfirmationModal
import com.nyx.nyxchat.ui.components.DeleteConfirmationType
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.InfoModal
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.platform.currentLocale
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import java.text.DateFormat
import java.time.ZoneId
import java.util.Date

private val AvatarSize = 96.dp
private val AvatarCornerRadius = 32.dp
private val ActionLabelWidth = 80.dp
private const val DISABLED_ALPHA = 0.4f

/** What one contact's calls were, with the actions that act on the contact. Deleting here is local to this phone. */
@Composable
fun CallInfoScreen(
    navigationHandler: NavigationHandler,
    modifier: Modifier = Modifier,
    viewModel: CallInfoViewModel = hiltViewModel(),
    callViewModel: ChatCallViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val listed by callViewModel.listed.collectAsStateWithLifecycle()
    val tor by callViewModel.tor.collectAsStateWithLifecycle()
    val startCall = rememberCallStarter(callViewModel)
    var menuOpen by rememberSaveable { mutableStateOf(false) }
    var confirmingBlock by rememberSaveable { mutableStateOf(false) }
    val conversationId = viewModel.conversationId
    val name = state.contact?.displayName ?: stringResource(R.string.chat_unknown_user)
    val entry = callViewModel.entry(state.isLiveContact && state.isSetUp, listed, tor)
    val openChat = { navigationHandler.navigate(Destinations.chatRoute(conversationId)) { launchSingleTop = true } }

    LaunchedEffect(state.isEmpty) {
        if (state.isEmpty) navigationHandler.navigateUp()
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = NyxTheme.colors.background,
        topBar = { TopBar(onBack = navigationHandler::navigateUp, onMore = { menuOpen = true }) },
    ) { padding ->
        val zone = remember { ZoneId.systemDefault() }
        val locale = currentLocale()
        val days = remember(state.calls, locale) { groupByDay(state.calls, System.currentTimeMillis(), zone, locale) }
        val timeFormat = remember(locale) { DateFormat.getTimeInstance(DateFormat.SHORT, locale) }
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(bottom = Dimensions.spacingXLarge),
        ) {
            item {
                Header(
                    name = name,
                    seed = conversationId,
                    avatar = state.contact?.avatarRef,
                    callsDimmed = state.blocked || !entry.isCallable(),
                    onMessage = openChat,
                    onCall = { media -> if (!state.blocked) startCall(conversationId, media, entry) },
                )
            }
            days.forEach { day ->
                item(key = day.rows.first().callId + "-day") {
                    Text(
                        text = day.label.text(),
                        style = MaterialTheme.typography.titleSmall,
                        color = NyxTheme.colors.contentSecondary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Dimensions.contentPaddingHorizontal, vertical = Dimensions.spacingSmall)
                            .semantics { heading() },
                    )
                }
                items(day.rows, key = { it.callId }) { row -> CallEntry(row, timeFormat) }
            }
        }
    }

    if (menuOpen) {
        BottomSheetModal(title = "", onDismiss = { menuOpen = false }) {
            ChatMenuItem(
                label = stringResource(R.string.call_info_delete_log),
                icon = NyxIcons.Trash,
                onClick = {
                    menuOpen = false
                    viewModel.onDeleteLogClicked()
                },
            )
            if (state.isLiveContact) {
                ChatMenuItem(
                    label = stringResource(if (state.blocked) R.string.chat_menu_unblock else R.string.chat_menu_block),
                    icon = if (state.blocked) NyxIcons.UserCheck else NyxIcons.UserMinus,
                    onClick = {
                        menuOpen = false
                        if (state.blocked) callViewModel.block(conversationId, false) else confirmingBlock = true
                    },
                )
            }
            ChatMenuItem(
                label = stringResource(R.string.chat_menu_action_chat),
                icon = NyxIcons.MessageCircle,
                onClick = {
                    menuOpen = false
                    openChat()
                },
            )
        }
    }

    DeleteConfirmationModal(
        isVisible = state.confirmingDelete,
        itemType = DeleteConfirmationType.CHAT,
        onDeleteConfirmed = { viewModel.onDeleteLogConfirmed() },
        onDismiss = viewModel::onDeleteLogDismissed,
        title = stringResource(R.string.call_info_delete_log_confirm_title),
        message = stringResource(R.string.call_info_delete_log_confirm_body),
    )

    if (confirmingBlock) {
        InfoModal(
            isVisible = true,
            title = stringResource(R.string.chat_block_title, name),
            message = stringResource(R.string.chat_block_message),
            primaryButtonText = stringResource(R.string.chat_menu_block),
            secondaryButtonText = stringResource(R.string.button_cancel),
            onPrimaryClick = {
                confirmingBlock = false
                callViewModel.block(conversationId, true)
            },
            onSecondaryClick = { confirmingBlock = false },
            onDismiss = { confirmingBlock = false },
        )
    }
}

@Composable
private fun TopBar(onBack: () -> Unit, onMore: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.spacingSmall, vertical = Dimensions.spacingSmall),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            NyxIcon(
                glyph = NyxIcons.ChevronLeft,
                contentDescription = stringResource(R.string.settings_content_desc_back),
                modifier = Modifier.size(Dimensions.iconSizeMedium),
                tint = NyxTheme.colors.content,
            )
        }
        Text(
            text = stringResource(R.string.call_info_title),
            style = MaterialTheme.typography.titleLarge,
            color = NyxTheme.colors.content,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        IconButton(onClick = onMore) {
            NyxIcon(
                glyph = NyxIcons.DotsVertical,
                contentDescription = stringResource(R.string.chat_more_options),
                modifier = Modifier.size(Dimensions.iconSizeMedium),
                tint = NyxTheme.colors.content,
            )
        }
    }
}

@Composable
private fun Header(name: String, seed: String, avatar: AvatarRef?, callsDimmed: Boolean, onMessage: () -> Unit, onCall: (CallMedia) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.contentPaddingHorizontal, vertical = Dimensions.sectionGap),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
    ) {
        AvatarImage(name = name, seed = seed, imageUrl = null, avatar = avatar, size = AvatarSize, cornerRadius = AvatarCornerRadius, contentDescription = null)
        Text(
            text = name,
            style = MaterialTheme.typography.titleLarge,
            color = NyxTheme.colors.content,
            textAlign = TextAlign.Center,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(Dimensions.sectionGap)) {
            HeaderAction(NyxIcons.MessageCircle, stringResource(R.string.chat_menu_action_chat), dimmed = false, onClick = onMessage)
            HeaderAction(NyxIcons.Phone, stringResource(R.string.call_voice_call), dimmed = callsDimmed) { onCall(CallMedia.AUDIO) }
            HeaderAction(NyxIcons.Video, stringResource(R.string.call_video_call), dimmed = callsDimmed) { onCall(CallMedia.VIDEO) }
        }
    }
}

@Composable
private fun HeaderAction(glyph: NyxGlyph, label: String, dimmed: Boolean, onClick: () -> Unit) {
    Column(
        modifier = Modifier.width(ActionLabelWidth).alpha(if (dimmed) DISABLED_ALPHA else 1f),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
    ) {
        GlassButton(
            text = "",
            onClick = onClick,
            icon = glyph,
            isRound = true,
            size = ButtonSize.Medium,
            contentDescription = label,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = NyxTheme.colors.contentSecondary,
            textAlign = TextAlign.Center,
            maxLines = 2,
        )
    }
}

@Composable
private fun CallEntry(row: CallLogRow, timeFormat: DateFormat) {
    val outcome = callOutcomeText(row.direction, row.outcome)
    val label = if (row.media == CallMedia.VIDEO) "$outcome, ${stringResource(R.string.call_log_video)}" else outcome
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.contentPaddingHorizontal, vertical = Dimensions.spacingSmall)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
    ) {
        NyxIcon(
            glyph = callOutcomeGlyph(row.direction, row.outcome),
            contentDescription = null,
            tint = NyxTheme.colors.contentSecondary,
            modifier = Modifier.size(20.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, style = MaterialTheme.typography.bodyLarge, color = NyxTheme.colors.content)
            callDurationText(row.durationMs)?.let {
                Text(text = it, style = MaterialTheme.typography.bodySmall, color = NyxTheme.colors.contentSecondary)
            }
        }
        Text(
            text = timeFormat.format(Date(row.startedAtMs)),
            style = MaterialTheme.typography.bodySmall,
            color = NyxTheme.colors.contentSecondary,
        )
    }
}
