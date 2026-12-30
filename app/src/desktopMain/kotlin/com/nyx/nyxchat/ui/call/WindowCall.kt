package com.nyx.nyxchat.ui.call

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallQuality
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.ui.backup.KeepScreenOn
import com.nyx.nyxchat.ui.components.AvatarImage
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassBackdrop
import com.nyx.nyxchat.ui.components.GlassScene
import com.nyx.nyxchat.ui.components.ModalFrame
import com.nyx.nyxchat.ui.components.glassFill
import com.nyx.nyxchat.ui.components.glassRing
import com.nyx.nyxchat.ui.components.rememberMotionReduced
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.BackHandler
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxDarkColors
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import com.nyx.nyxchat.ui.window.WindowIconButton
import kotlin.math.roundToInt

private val IncomingWidth = 340.dp
private val BarWidth = 300.dp
private val BarGap = 12.dp
private val BarShape = RoundedCornerShape(20.dp)
private val PillShape = RoundedCornerShape(18.dp)
private val ControlsShape = RoundedCornerShape(48.dp)
private val OwnPictureShape = RoundedCornerShape(16.dp)
private val HangUpSize = 64.dp
private val CornerButton = 44.dp
private const val HANG_UP_TURN = 135f
private const val FAINT_ALPHA = 0.08f
private const val RING_ALPHA = 0.05f
private const val MEDIA_GLASS_ALPHA = 0.5f
private const val LIGHT_FOOT_ALPHA = 0.065f

/** Our own picture in the corner of the call. */
private val OwnPicture = Modifier.padding(top = 66.dp, end = 20.dp).shadow(16.dp, OwnPictureShape).size(200.dp, 132.dp)

/** The controls lie on a picture, which is as dark in both palettes. */
private val LocalOverMedia = compositionLocalOf { false }

/** Gives a 1:1 call in [content] the look of the window: a ring in a dialog, a call in the pane or as a bar over another chat. */
@Composable
fun WindowCallLook(place: CallPlace, content: @Composable () -> Unit) {
    val look = remember(place) {
        CallLook(
            screen = { WindowCall(it, place) },
            incoming = { decline, accept, audioOnly -> WindowIncomingActions(decline, accept, audioOnly) },
            control = { control, description, onClick -> WindowControl(control, description, onClick) },
        )
    }
    CompositionLocalProvider(LocalCallLook provides look, content = content)
}

@Composable
private fun WindowCall(ui: CallScreenUi, place: CallPlace) {
    val state = ui.state
    // A ring that ends unanswered says so in its own dialog
    var rang by remember { mutableStateOf(false) }
    if (state.phase != CallPhase.ENDED) rang = state.phase == CallPhase.RINGING || state.phase == CallPhase.PENDING_UNLOCK
    MarkRow(ui, place)
    // Moved, not composed anew, as the call changes its picture or turns into a bar: what its Answer asks stays open
    val card = remember { movableContentOf { second: (@Composable () -> Unit)? -> second?.invoke() } }
    val second = @Composable { card(ui.second) }
    val pinPad = ui.pinPad
    when {
        pinPad != null -> CallSurface(place, whole = true) { Box(Modifier.callBackdrop().navigationBarsPadding()) { pinPad() } }
        state.phase == CallPhase.IDLE -> Unit
        rang -> IncomingDialog(ui)
        place.isAside -> CallBar(ui, place, second)
        else -> CallSurface(place, whole = place.pane == null || place.filled) { RunningCall(ui, place, second) }
    }
}

/** Tells the list which chat is on a call. A call that names nobody, as one of a hidden chat does, marks no row. */
@Composable
private fun MarkRow(ui: CallScreenUi, place: CallPlace) {
    val state = ui.state
    val call = state.call
    val up = state.phase == CallPhase.ACTIVE || state.phase == CallPhase.RECONNECTING
    val row = call?.connectedAtMs?.takeIf { up && state.named }?.let { since -> call.conversationId?.let { CallRow(it, since) } }
    DisposableEffect(row) {
        place.row = row
        onDispose { place.row = null }
    }
}

/** The part of the window the call lies over: the pane beside the list, or all of it. It takes the keys while it is there. */
@Composable
private fun CallSurface(place: CallPlace, whole: Boolean, content: @Composable () -> Unit) {
    var origin by remember { mutableStateOf(Offset.Zero) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    DisposableEffect(whole) {
        place.covers = if (whole) UnderCall.WINDOW else UnderCall.PANE
        onDispose { place.covers = UnderCall.NOTHING }
    }
    // The pane was measured from the window's left edge, so the call is placed from it in a right-to-left language too
    Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() }, contentAlignment = AbsoluteAlignment.TopLeft) {
        val pane = place.pane?.takeUnless { whole }?.translate(-origin)
        val where = if (pane == null) {
            Modifier.fillMaxSize()
        } else {
            with(LocalDensity.current) { Modifier.absoluteOffset { IntOffset(pane.left.roundToInt(), pane.top.roundToInt()) }.size(pane.width.toDp(), pane.height.toDp()) }
        }
        // A pointer handler makes this a hit target, so nothing under it can be clicked
        Box(where.pointerInput(Unit) {}.focusRequester(focus).focusable()) { content() }
    }
}

@Composable
private fun RunningCall(ui: CallScreenUi, place: CallPlace, second: @Composable () -> Unit) {
    val video = ui.viewModel.video
    val remote by video.remoteVideoLive.collectAsState()
    val local by video.localVideo.collectAsState()
    val up = ui.state.phase == CallPhase.ACTIVE || ui.state.phase == CallPhase.RECONNECTING
    KeepScreenOn(enabled = ui.state.named && up && (remote || local))
    // Escape leads back to what was there: out of the whole window first, then out of the call's screen
    BackHandler(enabled = place.signedIn) { if (place.filled && place.pane != null) place.filled = false else place.aside = true }
    if (up && remote) VideoCall(ui, place, local, second) else VoiceCall(ui, place, ownPicture = up && local && ui.state.named, second)
}

@Composable
private fun VoiceCall(ui: CallScreenUi, place: CallPlace, ownPicture: Boolean, second: @Composable () -> Unit) {
    val colors = NyxTheme.colors
    val state = ui.state
    val title = callTitle(state, ui.name)
    val foot = if (colors.isDark) colors.mediaScrim else colors.solid(colors.accent, LIGHT_FOOT_ALPHA)
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(colors.background, foot)))) {
        Column(Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp, bottom = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                AvatarImage(name = title, seed = state.avatarSeed, avatar = ui.avatar, size = 128.dp, cornerRadius = 64.dp, contentDescription = null)
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(title, style = nameStyle(32.sp, 38.sp), color = colors.content, textAlign = TextAlign.Center)
                    Text(
                        text = callStatus(state, ui.name),
                        style = statusStyle(16.sp, 24.sp),
                        color = colors.contentSecondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    PoorConnection(ui)
                }
            }
            ControlRow(ui, place)
        }
        if (ownPicture) {
            VideoStage(ui.viewModel.video, named = true, remote = false, local = true, remoteScreen = false, Modifier.fillMaxSize(), selfView = OwnPicture)
        }
        SecondCard(second)
        Corners(place)
    }
}

@Composable
private fun VideoCall(ui: CallScreenUi, place: CallPlace, local: Boolean, second: @Composable () -> Unit) {
    val state = ui.state
    val onPicture = NyxDarkColors.content
    CompositionLocalProvider(LocalOverMedia provides true) {
        GlassScene {
            Box(Modifier.fillMaxSize()) {
                GlassBackdrop(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().background(NyxTheme.colors.mediaScrim)) {
                        VideoStage(ui.viewModel.video, state.named, remote = true, local, state.shownCall?.remoteScreenSharing == true, Modifier.fillMaxSize(), selfView = OwnPicture)
                    }
                }
                val start = when {
                    place.signedIn && place.pane == null -> place.windowButtons + CornerButton + 16.dp
                    place.filled -> place.windowButtons + 20.dp
                    else -> 20.dp
                }
                Row(
                    modifier = Modifier.padding(start = start, top = 14.dp, end = 80.dp).mediaGlass(PillShape).padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(callTitle(state, ui.name), style = nameStyle(16.sp, 20.sp), color = onPicture, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Text(callStatus(state, ui.name), style = statusStyle(14.sp, 20.sp), color = onPicture)
                    PoorConnection(ui)
                }
                ControlRow(ui, place, Modifier.align(Alignment.BottomCenter).padding(bottom = 28.dp).mediaGlass(ControlsShape).padding(horizontal = 20.dp, vertical = 12.dp))
                SecondCard(second)
                Corners(place, Modifier.mediaGlass(RoundedCornerShape(14.dp)), tint = onPicture)
            }
        }
    }
}

@Composable
private fun Modifier.mediaGlass(shape: RoundedCornerShape): Modifier = glassFill(shape).background(NyxDarkColors.mediaScrim.copy(alpha = MEDIA_GLASS_ALPHA), shape)

/** The way back to the chats in a narrow window, or the button that gives the call the whole window and takes it back. */
@Composable
private fun BoxScope.Corners(place: CallPlace, surface: Modifier = Modifier, tint: Color = NyxTheme.colors.content) {
    if (!place.signedIn) return
    if (place.pane == null) {
        WindowIconButton(
            icon = NyxIcons.ChevronLeft,
            label = stringResource(R.string.desktop_call_back_to_chat),
            onClick = { place.aside = true },
            modifier = Modifier.align(Alignment.TopStart).padding(start = place.windowButtons + 8.dp, top = 4.dp).then(surface),
            tint = tint,
        )
    } else {
        WindowIconButton(
            icon = if (place.filled) NyxIcons.ArrowsDiagonalMinimize else NyxIcons.ArrowsDiagonal,
            label = stringResource(if (place.filled) R.string.desktop_call_unfill else R.string.desktop_call_fill),
            onClick = { place.filled = !place.filled },
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 10.dp, end = 14.dp).then(surface),
            iconSize = 20.dp,
            tint = tint,
        )
    }
}

/** A second caller's card, under the buttons of the corners; here before anyone calls, so that a screen reader says what comes into it. */
@Composable
private fun BoxScope.SecondCard(card: @Composable () -> Unit) {
    Box(Modifier.align(Alignment.TopCenter).padding(top = 56.dp).semantics { liveRegion = LiveRegionMode.Polite }) { card() }
}

@Composable
private fun PoorConnection(ui: CallScreenUi) {
    if (ui.state.phase != CallPhase.ACTIVE || ui.controls.quality == CallQuality.GOOD) return
    val color = if (LocalOverMedia.current) NyxDarkColors.contentSecondary else NyxTheme.colors.contentSecondary
    Text(stringResource(R.string.call_poor_connection), style = statusStyle(13.sp, 18.sp), color = color)
}

/** Microphone, camera, hang up, screen and devices of a call that is up; only the way out until then. */
@Composable
private fun ControlRow(ui: CallScreenUi, place: CallPlace, modifier: Modifier = Modifier) {
    val state = ui.state
    val viewModel = ui.viewModel
    val hangUp = { viewModel.send(CallEvent.HangUp) }
    Row(
        modifier = modifier.heightIn(min = HangUpSize),
        horizontalArrangement = Arrangement.spacedBy(if (place.pane == null) 12.dp else 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (state.phase) {
            CallPhase.ACTIVE, CallPhase.RECONNECTING -> {
                ControlButton(
                    look = controlLook(CallControl.MUTE, ui.controls.muted),
                    description = muteLabel(ui.controls.muted),
                    onClick = { viewModel.setMuted(!ui.controls.muted) },
                )
                if (ui.controls.routes.size > 1) SpeakerControl(ui.controls.route, ui.controls.routes, viewModel::setRoute)
                val cameraOn = state.call?.cameraEnabled == true
                ControlButton(
                    look = controlLook(CallControl.CAMERA, cameraOn),
                    description = stringResource(if (cameraOn) R.string.call_camera_off else R.string.call_camera_on),
                    onClick = rememberCameraToggle(cameraOn, viewModel::setCamera),
                )
                WindowHangUp(HangUpSize, hangUp)
                ScreenShareControl(sharing = state.call?.screenSharing == true, onShare = viewModel::setScreenShare)
                CallDeviceMenu()
            }
            CallPhase.FETCHING, CallPhase.PREPARING, CallPhase.OFFERED, CallPhase.ACCEPTING, CallPhase.CONNECTING -> WindowHangUp(HangUpSize, hangUp)
            else -> Unit
        }
    }
}

@Composable
private fun muteLabel(muted: Boolean): String = stringResource(if (muted) R.string.call_unmute else R.string.call_mute)

/** A round control, filled solid while it is on. */
@Composable
private fun WindowControl(look: ControlLook, description: String, onClick: () -> Unit, size: Dp = 56.dp, corner: Dp = 28.dp) {
    val colors = if (LocalOverMedia.current) NyxDarkColors else NyxTheme.colors
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(corner))
            .background(if (look.circled) colors.content else colors.content.copy(alpha = FAINT_ALPHA))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = description
                selected = look.circled
            },
        contentAlignment = Alignment.Center,
    ) {
        NyxIcon(glyph = look.glyph, contentDescription = null, modifier = Modifier.size(if (size > CornerButton) 24.dp else 20.dp), tint = if (look.circled) colors.onContent else colors.content)
    }
}

@Composable
private fun WindowHangUp(size: Dp, onClick: () -> Unit) {
    CircleButton(Modifier.background(NyxTheme.colors.danger), stringResource(R.string.call_hang_up), onClick, size) { HangUpGlyph(if (size > CornerButton) 28.dp else 20.dp) }
}

@Composable
private fun HangUpGlyph(size: Dp) {
    NyxIcon(glyph = NyxIcons.PhoneFilled, contentDescription = null, modifier = Modifier.size(size).rotate(HANG_UP_TURN), tint = NyxTheme.colors.onSolid)
}

/** The call while something else is open: who, how long, the microphone and the way out, and the stop of a share; a click leads back to it. */
@Composable
private fun CallBar(ui: CallScreenUi, place: CallPlace, second: @Composable () -> Unit) {
    val colors = NyxTheme.colors
    val state = ui.state
    val viewModel = ui.viewModel
    val title = callTitle(state, ui.name)
    // A share would otherwise go on with nothing on the screen that says so or stops it
    val sharing = state.call?.run { screenSharing || screenStarting } == true
    Box(Modifier.fillMaxSize()) {
        val width = if (sharing) BarWidth + CornerButton + BarGap else BarWidth
        Column(Modifier.align(Alignment.TopEnd).padding(top = 80.dp, end = 20.dp).width(width), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.shadow(16.dp, BarShape).glassFill(BarShape).pointerInput(Unit) {}.padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(BarGap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                        .clickable(onClickLabel = stringResource(R.string.desktop_call_return), role = Role.Button) { place.aside = false },
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AvatarImage(name = title, seed = state.avatarSeed, avatar = ui.avatar, size = 42.dp, cornerRadius = 21.dp, contentDescription = null)
                    Column {
                        Text(title, style = nameStyle(16.sp, 21.sp), color = colors.content, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(callStatus(state, ui.name), style = statusStyle(13.sp, 18.sp), color = colors.contentSecondary)
                    }
                }
                if (state.phase == CallPhase.ACTIVE || state.phase == CallPhase.RECONNECTING) {
                    val muted = ui.controls.muted
                    WindowControl(controlLook(CallControl.MUTE, muted), muteLabel(muted), { viewModel.setMuted(!muted) }, size = CornerButton, corner = 12.dp)
                }
                if (sharing) {
                    val stop = stringResource(R.string.call_screen_share_stop)
                    WindowControl(controlLook(CallControl.SCREEN, true), stop, { viewModel.setScreenShare(null) }, size = CornerButton, corner = 12.dp)
                }
                if (state.phase != CallPhase.ENDED) WindowHangUp(CornerButton) { viewModel.send(CallEvent.HangUp) }
            }
            Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) { second() }
        }
    }
}

/** A ring, over the blurred window; what answers it and what the answer asks is the shared screen's. */
@Composable
private fun IncomingDialog(ui: CallScreenUi) {
    val colors = NyxTheme.colors
    val state = ui.state
    val title = callTitle(state, ui.name)
    ModalFrame(onDismiss = null, width = IncomingWidth) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(start = 24.dp, top = 32.dp, end = 24.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ui.second?.invoke()
            Ring(18.dp) {
                Ring(16.dp) { AvatarImage(name = title, seed = state.avatarSeed, avatar = ui.avatar, size = 96.dp, cornerRadius = 48.dp, contentDescription = null) }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = nameStyle(28.sp, 34.sp), color = colors.content, textAlign = TextAlign.Center)
                Text(callStatus(state, ui.name), style = statusStyle(15.sp, 22.sp), color = colors.contentSecondary, textAlign = TextAlign.Center)
            }
            if (state.phase != CallPhase.ENDED) CallActions(state, ui.controls, ui.viewModel, glassHangUp = false, reducedMotion = rememberMotionReduced())
        }
    }
}

@Composable
private fun Ring(width: Dp, content: @Composable () -> Unit) {
    Box(Modifier.background(NyxTheme.colors.content.copy(alpha = RING_ALPHA), CircleShape).padding(width)) { content() }
}

@Composable
private fun WindowIncomingActions(onDecline: () -> Unit, onAccept: () -> Unit, onAcceptAudioOnly: (() -> Unit)?) {
    val colors = NyxTheme.colors
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(64.dp)) {
            Choice(stringResource(R.string.call_decline), onDecline) {
                Box(Modifier.size(HangUpSize).background(colors.danger, CircleShape), contentAlignment = Alignment.Center) { HangUpGlyph(28.dp) }
            }
            Choice(stringResource(R.string.call_answer), onAccept) {
                Box(Modifier.size(HangUpSize).glassRing(CircleShape).padding(4.dp).background(colors.content, CircleShape), contentAlignment = Alignment.Center) {
                    NyxIcon(glyph = NyxIcons.PhoneFilled, contentDescription = null, modifier = Modifier.size(26.dp), tint = colors.onContent)
                }
            }
        }
        onAcceptAudioOnly?.let { FlatButton(stringResource(R.string.call_answer_without_video), it, ButtonSize.Window) }
    }
}

@Composable
private fun Choice(label: String, onClick: () -> Unit, circle: @Composable () -> Unit) {
    Column(
        modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        circle()
        Text(label, style = statusStyle(13.sp, 18.sp), color = NyxTheme.colors.content)
    }
}

@Composable
private fun nameStyle(size: TextUnit, line: TextUnit): TextStyle = TextStyle(fontFamily = BricolageGrotesque, fontWeight = FontWeight.Normal, fontSize = size, lineHeight = line, letterSpacing = tracked(size * -0.05f))

/** Figures of one width, so a running time does not shift. */
private fun statusStyle(size: TextUnit, line: TextUnit): TextStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = size, lineHeight = line, fontFeatureSettings = "tnum")
