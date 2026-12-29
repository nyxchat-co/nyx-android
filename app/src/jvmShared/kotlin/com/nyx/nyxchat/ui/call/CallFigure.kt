package com.nyx.nyxchat.ui.call

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme

private const val AVATAR_CENTRE_FRACTION = 0.3f

/** What every state of a call is drawn on. */
@Composable
internal fun Modifier.callBackdrop(): Modifier = fillMaxSize().background(Brush.verticalGradient(listOf(NyxTheme.colors.background, NyxTheme.colors.mediaScrim))).statusBarsPadding()

/**
 * A call with no picture yet: the [avatar] with its [heading] at one height, and the [actions] at the bottom. [between] lies over the first two
 * and under the actions. One that is [crowded] goes without the avatar where the heading would run into the actions.
 */
@Composable
internal fun CallFigure(
    avatar: @Composable () -> Unit,
    heading: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    between: @Composable BoxScope.() -> Unit = {},
    crowded: Boolean = false,
    actions: @Composable () -> Unit,
) {
    val headingHeight = with(LocalDensity.current) { MaterialTheme.typography.titleLarge.lineHeight.toDp() + MaterialTheme.typography.bodyLarge.lineHeight.toDp() } + Dimensions.textGap
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val avatarTop = maxHeight * AVATAR_CENTRE_FRACTION - HaloRadius
        val avatarFits = !crowded || maxHeight >= HaloRadius * 2 + headingHeight + ActionSize + Dimensions.spacingXLarge
        Column(modifier = Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(avatarTop.coerceAtLeast(0.dp)))
            if (avatarFits) avatar()
            heading()
        }
        between()
        Box(modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = Dimensions.spacingXLarge)) { actions() }
    }
}

@Composable
internal fun CallHeading(title: String, status: String, more: @Composable ColumnScope.() -> Unit = {}) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Dimensions.textGap)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = NyxTheme.colors.content,
            textAlign = TextAlign.Center,
        )
        Text(
            text = status,
            style = MaterialTheme.typography.bodyLarge,
            color = NyxTheme.colors.content.copy(alpha = 0.7f),
            textAlign = TextAlign.Center,
        )
        more()
    }
}

/** An answered ring that names nobody, until its call is up. The 1:1 call's window and the group call's both show it, so that one gives way to the other unseen. */
@Composable
internal fun ConnectingCall(onHangUp: () -> Unit) {
    val title = stringResource(R.string.call_caller_generic)
    CallFigure(
        avatar = { AvatarHalo(title, seed = "", avatar = null, ripples = false, reducedMotion = false) },
        heading = { CallHeading(title, stringResource(R.string.call_connecting)) },
        actions = { HangUp(glass = false, onClick = onHangUp) },
    )
}
