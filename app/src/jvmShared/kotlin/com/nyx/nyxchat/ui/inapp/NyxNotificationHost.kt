package com.nyx.nyxchat.ui.inapp

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.GlowCheckmark
import com.nyx.nyxchat.ui.components.glassFill
import com.nyx.nyxchat.ui.components.rememberMotionReduced
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.utils.rememberPlatformContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.onSubscription
import kotlin.math.abs

/**
 * The glass banner under the status bar, for whatever [notifier] raises. Place it over the app
 * content inside a [com.nyx.nyxchat.ui.components.GlassScene] whose backdrop is that content, so
 * the glass blurs what it floats over; [onShowingChange] tells when to record that backdrop. It slides and fades in (only fades with
 * animations off), goes after a few seconds and can be swiped up or aside. A [InAppNotifier.standing]
 * notice stays, and is back once an event over it has gone. While [isLocked] says so, a notice for past
 * the PIN is dropped.
 */
@Composable
fun NyxNotificationHost(
    notifier: InAppNotifier,
    modifier: Modifier = Modifier,
    isLocked: StateFlow<Boolean> = NEVER_LOCKED,
    onShowingChange: (Boolean) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val controller = remember { NoticeController(scope) }
    val lifecycleOwner = LocalLifecycleOwner.current
    // RESUMED, as for the toasts before it: a notice that lands while the user is in another app
    // is not announced over that app
    LaunchedEffect(notifier, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            notifier.notices
                .onSubscription { notifier.takeEarly()?.let { emit(it) } }
                .collect { if (!it.isPastPinOnly || !isLocked.value) controller.post(it) }
        }
    }

    LaunchedEffect(notifier) { notifier.withdrawals.collect(controller::withdraw) }

    val event by controller.shown.collectAsState()
    val standing by notifier.standing.collectAsState()
    val shown = event ?: remember(standing) { standing?.let { ShownNotice(STANDING_ID, it) } }
    var rendered by remember { mutableStateOf<ShownNotice?>(null) }
    val visible = remember { MutableTransitionState(false) }
    LaunchedEffect(shown) {
        shown?.let { rendered = it }
        visible.targetState = shown != null
    }
    LaunchedEffect(visible.currentState, visible.isIdle) {
        if (visible.isIdle && !visible.currentState) rendered = null
    }

    val locked by isLocked.collectAsState()
    LaunchedEffect(locked) {
        if (locked && rendered?.notice?.isPastPinOnly == true) {
            controller.dismiss()
            rendered = null
        }
    }

    val isShowing = rendered != null
    LaunchedEffect(isShowing) { onShowingChange(isShowing) }
    val showing = rendered ?: return
    val reducedMotion = rememberMotionReduced()
    AnimatedVisibility(
        visibleState = visible,
        // Read as it draws: after a lock in the background the first frame comes before the recomposition
        modifier = modifier.drawWithContent { if (!locked || !showing.notice.isPastPinOnly) drawContent() },
        enter = if (reducedMotion) fadeIn() else fadeIn() + slideInVertically { -it },
        exit = if (reducedMotion) fadeOut() else fadeOut() + slideOutVertically { -it },
    ) {
        NoticeBanner(
            shown = showing,
            onHold = controller::hold,
            onRelease = controller::release,
            onDismiss = if (showing.id == STANDING_ID) {
                null
            } else {
                {
                    controller.dismiss()
                    showing.notice.onDismiss?.invoke()
                }
            },
        )
    }
}

@Composable
private fun NoticeBanner(
    shown: ShownNotice,
    onHold: () -> Unit,
    onRelease: () -> Unit,
    onDismiss: (() -> Unit)?,
) {
    val notice = shown.notice
    val context = rememberPlatformContext()
    val colors = NyxTheme.colors
    val toneColor = if (notice.tone == NoticeTone.Error) colors.errorText else colors.content
    val title = context.getString(notice.title.res, *notice.title.args.toTypedArray())
    val body = notice.body?.let { context.getString(it.res, *it.args.toTypedArray()) }
    val dismissLabel = stringResource(R.string.welcome_restore_notice_dismiss)
    val swipeDistance = with(LocalDensity.current) { SWIPE_DISMISS.toPx() }
    var dragX by remember(shown.id) { mutableFloatStateOf(0f) }
    var dragY by remember(shown.id) { mutableFloatStateOf(0f) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = Dimensions.contentMaxWidth)
            .padding(horizontal = Dimensions.contentPaddingHorizontal, vertical = Dimensions.spacingSmall)
            .graphicsLayer {
                translationX = dragX
                translationY = dragY
                alpha = 1f - (maxOf(abs(dragX), -dragY) / swipeDistance / 2f).coerceIn(0f, 0.5f)
            }
            .pointerInput(shown.id) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    onHold()
                    try {
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            event.changes.forEach { change ->
                                val move = change.positionChange()
                                dragX += move.x
                                dragY = (dragY + move.y).coerceAtMost(0f)
                            }
                        } while (event.changes.any { it.pressed })
                        val tapped = notice.onDismiss != null && maxOf(abs(dragX), -dragY) < viewConfiguration.touchSlop
                        if (onDismiss != null && (tapped || -dragY > swipeDistance || abs(dragX) > swipeDistance)) {
                            onDismiss()
                        } else {
                            dragX = 0f
                            dragY = 0f
                        }
                    } finally {
                        onRelease()
                    }
                }
            }
            .glassFill(RoundedCornerShape(Dimensions.modalCornerRadius))
            .semantics(mergeDescendants = true) {
                liveRegion = LiveRegionMode.Polite
                if (notice.onDismiss != null && onDismiss != null) {
                    dismiss(dismissLabel) {
                        onDismiss()
                        true
                    }
                }
            }
            .padding(horizontal = Dimensions.spacingMedium, vertical = Dimensions.spacingMedium - 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlowCheckmark(
            icon = notice.tone.glowGlyph(),
            contentDescription = if (notice.tone == NoticeTone.Error) stringResource(R.string.content_desc_error) else null,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 15.sp,
                fontFamily = BricolageGrotesque,
                fontWeight = FontWeight.SemiBold,
                color = toneColor,
                maxLines = if (notice.onDismiss != null || notice.tone == NoticeTone.Error) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (body != null) {
                Text(
                    text = body,
                    fontSize = 13.sp,
                    fontFamily = BricolageGrotesque,
                    color = colors.contentSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        notice.action?.let { action ->
            Box(
                modifier = Modifier
                    .defaultMinSize(minHeight = Dimensions.minTouchTarget)
                    .clickable(role = Role.Button) {
                        action.onClick()
                        onDismiss?.invoke()
                    }
                    .padding(horizontal = Dimensions.spacingSmall),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = context.getString(action.labelRes),
                    fontSize = 14.sp,
                    fontFamily = BricolageGrotesque,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.content,
                    textDecoration = TextDecoration.Underline,
                )
            }
        }
    }
}

private val SWIPE_DISMISS = 48.dp

/** The id of the standing notice; the controller's ids start at 1. */
private const val STANDING_ID = 0L
private val NEVER_LOCKED = MutableStateFlow(false)

/** The mark in the banner's glass ring: a check, an info circle, or an exclamation mark for an error. */
internal fun NoticeTone.glowGlyph(): NyxGlyph = when (this) {
    NoticeTone.Success -> NyxIcons.Check
    NoticeTone.Info -> NyxIcons.InfoCircle
    NoticeTone.Error -> NyxIcons.ExclamationMark
}
