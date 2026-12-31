package com.nyx.nyxchat.ui.gcall

import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.gcall.GroupCallFailure
import com.nyx.nyxchat.domain.gcall.GroupCallJoin
import com.nyx.nyxchat.domain.gcall.GroupCallOrigin
import com.nyx.nyxchat.domain.gcall.GroupCallPhase
import com.nyx.nyxchat.domain.gcall.GroupCallState
import com.nyx.nyxchat.ui.backup.KeepScreenOn
import com.nyx.nyxchat.ui.call.CallControl
import com.nyx.nyxchat.ui.call.CallDeviceMenu
import com.nyx.nyxchat.ui.call.CallIpSheet
import com.nyx.nyxchat.ui.call.ConnectingCall
import com.nyx.nyxchat.ui.call.ControlButton
import com.nyx.nyxchat.ui.call.HangUp
import com.nyx.nyxchat.ui.call.ScreenShareControl
import com.nyx.nyxchat.ui.call.SpeakerControl
import com.nyx.nyxchat.ui.call.callBackdrop
import com.nyx.nyxchat.ui.call.controlLook
import com.nyx.nyxchat.ui.call.rememberCameraToggle
import com.nyx.nyxchat.ui.components.AvatarGradient
import com.nyx.nyxchat.ui.components.AvatarImage
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.AppPermission
import com.nyx.nyxchat.ui.platform.rememberPermissionRequest
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.utils.elapsedRealtimeMs
import kotlinx.coroutines.delay

private const val TILES_PER_PAGE = 6
private const val ENDED_SHOWN_MS = 2_500L
private val StripTile = 96.dp

/** How the call's people are laid out: a grid of pages, or the one who speaks large with the others in a row. */
private enum class Layout { GRID, SPEAKER }

/**
 * The group call window (`docs/protocols/group-calls.md`, "On screen"): the call's own screen, built from the 1:1 call's controls and tokens.
 * [join] is set when the window was opened to join a call that is not ours yet. What the person was asked and answered
 * is for that call: another one starts afresh.
 */
@Composable
fun GroupCallRoot(viewModel: GroupCallViewModel, join: GroupCallJoin?, onClose: () -> Unit) {
    key(join?.callId) { GroupCallWindow(viewModel, join, onClose) }
}

@Composable
private fun GroupCallWindow(viewModel: GroupCallViewModel, join: GroupCallJoin?, onClose: () -> Unit) {
    val state by viewModel.state.collectAsState()
    val title by viewModel.title.collectAsState()
    val locked by viewModel.isLocked.collectAsState()
    var joinFailed by remember { mutableStateOf<Int?>(null) }
    var asking by remember { mutableStateOf(false) }
    var confirmed by remember { mutableStateOf(join?.confirmed == true) }
    KeepScreenOn(enabled = state.showsVideo && !locked)
    LaunchedEffect(state.groupId, locked) { viewModel.loadTitle(state.groupId.takeUnless { locked }) }

    val ask = rememberPermissionRequest { outcome ->
        if (outcome.granted[AppPermission.Microphone] != true) {
            joinFailed = R.string.call_permission_microphone
        } else if (join != null) {
            // A refused camera joins with audio only; the camera control asks again in the call
            viewModel.join(join.copy(video = join.video && outcome.granted[AppPermission.Camera] == true), confirmed) { why ->
                when {
                    // Tor came on since the person was asked
                    why == GroupCallFailure.NOT_CONFIRMED -> asking = true
                    !state.isEngaged -> joinFailed = groupCallFailureText(why)
                }
            }
        }
    }
    val askPermissions = { ask(listOfNotNull(AppPermission.Microphone, AppPermission.Camera.takeIf { join?.video == true })) }
    LaunchedEffect(Unit) {
        if (join == null || state.isEngaged) return@LaunchedEffect
        // The window may still show the end of the call before this one
        viewModel.dismiss()
        when (viewModel.needsWarning(join.callId)) {
            null -> joinFailed = R.string.gcall_error_gone
            true -> if (confirmed) askPermissions() else asking = true
            false -> askPermissions()
        }
    }
    if (asking && !state.isEngaged) {
        CallIpSheet(
            confirmLabel = stringResource(R.string.call_ip_answer),
            onConfirm = {
                asking = false
                confirmed = true
                askPermissions()
            },
            onDismiss = {
                asking = false
                onClose()
            },
        )
    }
    LaunchedEffect(state.phase, state.failure) {
        if (state.failure == GroupCallFailure.NEEDS_SUBSCRIPTION) viewModel.askPaywall()
        when (state.phase) {
            GroupCallPhase.ENDED -> {
                delay(ENDED_SHOWN_MS)
                // The window still reads how the call ended as it closes
                onClose()
                viewModel.dismiss()
            }
            GroupCallPhase.IDLE -> if (join == null || joinFailed != null) onClose()
            else -> Unit
        }
    }
    LaunchedEffect(joinFailed) {
        if (joinFailed != null) {
            delay(ENDED_SHOWN_MS)
            onClose()
        }
    }
    Box(modifier = Modifier.callBackdrop()) {
        val failure = joinFailed
        when {
            failure != null -> Message(stringResource(failure))
            state.phase == GroupCallPhase.ENDED -> Message(stringResource(state.failure?.let(::groupCallFailureText) ?: R.string.call_ended))
            join?.origin == GroupCallOrigin.RING && (state.phase == GroupCallPhase.IDLE || state.phase == GroupCallPhase.JOINING) ->
                ConnectingCall(onHangUp = { if (!viewModel.hangUp()) onClose() })
            state.phase == GroupCallPhase.IDLE -> if (confirmed) Message(stringResource(R.string.call_connecting))
            locked -> LockedCall(state, viewModel)
            else -> CallContent(state, title, viewModel)
        }
    }
}

/** The one sentence for each reason a group call did not start, was not joined or ended by itself. */
@StringRes
internal fun groupCallFailureText(failure: GroupCallFailure): Int = when (failure) {
    GroupCallFailure.NEEDS_SUBSCRIPTION -> R.string.gcall_error_needs_subscription
    GroupCallFailure.GONE -> R.string.gcall_error_gone
    GroupCallFailure.RATE_LIMITED -> R.string.gcall_error_rate_limited
    GroupCallFailure.BUSY -> R.string.gcall_error_busy
    GroupCallFailure.MAIN_DEVICE_ONLY -> R.string.gcall_main_device_only
    GroupCallFailure.NOT_READY -> R.string.gcall_not_ready_here
    GroupCallFailure.MEDIA -> R.string.call_error_media
    GroupCallFailure.UNAVAILABLE, GroupCallFailure.NOT_CONFIRMED -> R.string.gcall_error_unavailable
}

@Composable
private fun Message(text: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text = text, style = MaterialTheme.typography.titleMedium, color = NyxTheme.colors.content, textAlign = TextAlign.Center, modifier = Modifier.padding(Dimensions.spacingLarge))
    }
}

/** The call while the app is locked, as the 1:1 call shows itself then: its time and controls, and nothing of the group, its people or their pictures. */
@Composable
private fun LockedCall(state: GroupCallState, viewModel: GroupCallViewModel) {
    LaunchedEffect(Unit) { viewModel.showVideoOf(emptySet(), null) }
    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Dimensions.textGap, Alignment.CenterVertically),
        ) {
            Text(text = stringResource(R.string.call_caller_generic), style = MaterialTheme.typography.titleLarge, color = NyxTheme.colors.content)
            Text(text = callStatus(state), style = MaterialTheme.typography.bodyLarge, color = NyxTheme.colors.content.copy(alpha = 0.7f))
        }
        Controls(state, viewModel)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CallContent(state: GroupCallState, title: String?, viewModel: GroupCallViewModel) {
    val video = viewModel.video
    var layout by remember { mutableStateOf(Layout.GRID) }
    var focusedKey by remember { mutableStateOf<String?>(null) }
    var showingPeople by remember { mutableStateOf(false) }
    val you = stringResource(R.string.gcall_you)
    val ownPicture by remember { viewModel.ownPicture() }.collectAsState(null)
    val self = TileModel("self", null, you, AvatarGradient.OWN_SEED, ownPicture, state.self.muted, state.self.cameraOn, speaking = false)
    val tiles = listOf(self) + state.participants.map { TileModel(it, shownName(it)) }
    val pages = tiles.chunked(TILES_PER_PAGE)
    val pager = rememberPagerState { pages.size.coerceAtLeast(1) }
    // The loudest speaker is shown large unless the person chose one
    val focused = tiles.firstOrNull { it.key == focusedKey } ?: tiles.firstOrNull { it.speaking && it.pid != null } ?: tiles.getOrNull(1) ?: self

    val sharer = state.participants.firstOrNull { it.pid == state.screenSharer }
    val shown = when {
        sharer != null -> tiles.take(TILES_PER_PAGE)
        layout == Layout.GRID -> pages.getOrNull(pager.currentPage).orEmpty()
        else -> listOf(focused) + tiles.filter { it !== focused }.take(TILES_PER_PAGE)
    }
    val shownPids = shown.mapNotNull { it.pid }.toSet()
    LaunchedEffect(shownPids, focused.pid, layout, sharer) {
        viewModel.showVideoOf(shownPids, focused.pid.takeIf { layout == Layout.SPEAKER && sharer == null })
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Header(state, title, layout, onLayout = { layout = if (layout == Layout.GRID) Layout.SPEAKER else Layout.GRID }, onPeople = { showingPeople = true })
        Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = Dimensions.spacingSmall)) {
            when {
                tiles.size == 1 -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(if (state.phase == GroupCallPhase.ACTIVE) R.string.gcall_waiting else R.string.call_connecting),
                        style = MaterialTheme.typography.bodyLarge,
                        color = NyxTheme.colors.content.copy(alpha = 0.7f),
                    )
                }
                sharer != null -> Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall)) {
                    ScreenTile(sharer, video, modifier = Modifier.weight(1f).fillMaxWidth())
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall), modifier = Modifier.fillMaxWidth()) {
                        items(tiles.take(TILES_PER_PAGE), key = { it.key }) { tile ->
                            ParticipantTile(tile, video, showVideo = true, modifier = Modifier.size(StripTile))
                        }
                    }
                }
                layout == Layout.GRID -> HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { page -> Grid(pages[page], video) }
                else -> Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall)) {
                    ParticipantTile(focused, video, showVideo = true, modifier = Modifier.weight(1f).fillMaxWidth())
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall), modifier = Modifier.fillMaxWidth()) {
                        items(tiles.filter { it !== focused }.take(TILES_PER_PAGE), key = { it.key }) { tile ->
                            ParticipantTile(tile, video, showVideo = true, modifier = Modifier.size(StripTile), onClick = { focusedKey = tile.key })
                        }
                    }
                }
            }
        }
        state.needsUpdate?.let { ControlsNote(stringResource(R.string.gcall_needs_update, it.name)) }
        Controls(state, viewModel)
    }
    if (showingPeople) PeopleSheet(tiles, onDismiss = { showingPeople = false })
}

@Composable
private fun Grid(tiles: List<TileModel>, video: com.nyx.nyxchat.domain.gcall.GroupCallVideo) {
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall)) {
        tiles.chunked(2).forEach { row ->
            Row(modifier = Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall)) {
                row.forEach { tile -> ParticipantTile(tile, video, showVideo = true, modifier = Modifier.weight(1f).fillMaxHeight()) }
                if (row.size == 1) Box(modifier = Modifier.weight(1f))
            }
        }
        // Pages of different fill keep their tiles the size of the full page
        repeat((TILES_PER_PAGE / 2) - tiles.chunked(2).size) { Box(modifier = Modifier.weight(1f)) }
    }
}

/** How long the call has lasted, or what it waits for. */
@Composable
private fun callStatus(state: GroupCallState): String {
    val connectedAt = state.connectedAtElapsedMs
    val elapsed by produceState(0L, connectedAt, state.phase) {
        if (connectedAt == null) return@produceState
        while (true) {
            value = elapsedRealtimeMs() - connectedAt
            delay(1_000 - value % 1_000)
        }
    }
    return when (state.phase) {
        GroupCallPhase.JOINING -> stringResource(R.string.call_connecting)
        GroupCallPhase.RECONNECTING -> stringResource(R.string.call_reconnecting)
        else -> "%02d:%02d".format(elapsed / 60_000, elapsed / 1_000 % 60)
    }
}

@Composable
private fun Header(state: GroupCallState, title: String?, layout: Layout, onLayout: () -> Unit, onPeople: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Dimensions.spacingMedium, vertical = Dimensions.spacingSmall),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimensions.textGapTight)) {
            Text(text = title.orEmpty(), style = MaterialTheme.typography.titleMedium, color = NyxTheme.colors.content, maxLines = 1)
            Text(
                text = "${callStatus(state)} · ${stringResource(R.string.gcall_participants_count, state.participants.size + 1)}",
                style = MaterialTheme.typography.bodyMedium,
                color = NyxTheme.colors.content.copy(alpha = 0.7f),
                modifier = Modifier.clickable(role = Role.Button, onClick = onPeople),
            )
        }
        val layoutLabel = stringResource(if (layout == Layout.GRID) R.string.gcall_view_speaker else R.string.gcall_view_grid)
        Box(
            modifier = Modifier
                .size(Dimensions.minTouchTarget)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onLayout)
                .semantics { contentDescription = layoutLabel },
            contentAlignment = Alignment.Center,
        ) {
            NyxIcon(glyph = if (layout == Layout.GRID) NyxIcons.Users else NyxIcons.Volume2, contentDescription = null, modifier = Modifier.size(24.dp), tint = NyxTheme.colors.content)
        }
    }
}

@Composable
private fun Controls(state: GroupCallState, viewModel: GroupCallViewModel) {
    val cameraOn = state.self.cameraOn
    val toggleCamera = rememberCameraToggle(cameraOn, viewModel::setCamera)
    if (state.self.muted) ControlsNote(stringResource(R.string.gcall_microphone_off))
    Row(
        modifier = Modifier.fillMaxWidth().background(NyxTheme.colors.background).navigationBarsPadding().padding(vertical = Dimensions.spacingLarge),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceEvenly) {
            ControlButton(
                look = controlLook(CallControl.MUTE, state.self.muted),
                description = stringResource(if (state.self.muted) R.string.call_unmute else R.string.call_mute),
                onClick = { viewModel.setMuted(!state.self.muted) },
            )
            if (state.self.routes.size > 1) SpeakerControl(state.self.route, state.self.routes, viewModel::setRoute)
            CallDeviceMenu()
        }
        HangUp(glass = false) { viewModel.hangUp() }
        Row(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceEvenly) {
            ControlButton(
                look = controlLook(CallControl.CAMERA, cameraOn),
                description = stringResource(if (cameraOn) R.string.call_camera_off else R.string.call_camera_on),
                onClick = toggleCamera,
            )
            if (cameraOn) {
                ControlButton(
                    look = controlLook(CallControl.FLIP, false),
                    description = stringResource(R.string.call_flip_camera),
                    onClick = viewModel::flipCamera,
                )
            }
            ScreenShareControl(sharing = state.self.sharingScreen, onShare = viewModel::setScreenShare)
        }
    }
}

/** A line over the controls. */
@Composable
private fun ControlsNote(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = NyxTheme.colors.content,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().background(NyxTheme.colors.background).padding(start = Dimensions.spacingMedium, top = Dimensions.spacingMedium, end = Dimensions.spacingMedium),
    )
}

@Composable
private fun PeopleSheet(tiles: List<TileModel>, onDismiss: () -> Unit) {
    BottomSheetModal(title = stringResource(R.string.gcall_participants), onDismiss = onDismiss) {
        tiles.forEach { tile ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = Dimensions.spacingSmall, vertical = Dimensions.spacingSmall),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
            ) {
                AvatarImage(name = tile.name, seed = tile.seed, avatar = tile.avatar, size = 40.dp, cornerRadius = 20.dp, contentDescription = null)
                Text(text = tile.label, style = MaterialTheme.typography.bodyLarge, color = NyxTheme.colors.content, modifier = Modifier.weight(1f), maxLines = 1)
                if (tile.muted) NyxIcon(glyph = NyxIcons.MicrophoneOffFilled, contentDescription = stringResource(R.string.gcall_muted), modifier = Modifier.size(20.dp), tint = NyxTheme.colors.content)
            }
        }
    }
}
