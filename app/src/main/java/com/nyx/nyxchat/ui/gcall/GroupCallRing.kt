package com.nyx.nyxchat.ui.gcall

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.call.AvatarHalo
import com.nyx.nyxchat.ui.call.CallFigure
import com.nyx.nyxchat.ui.call.CallHeading
import com.nyx.nyxchat.ui.call.IncomingActions
import com.nyx.nyxchat.ui.components.rememberMotionReduced
import com.nyx.nyxchat.ui.theme.NyxTheme

/** A group call's ring on the whole screen, laid out as a 1:1 ring that names nobody, whether the phone is locked or not. */
@Composable
internal fun GroupCallRing(onDecline: () -> Unit, onAnswer: () -> Unit) {
    val title = stringResource(R.string.call_caller_generic)
    val reducedMotion = rememberMotionReduced()
    Box(modifier = Modifier.fillMaxSize().background(NyxTheme.colors.background).statusBarsPadding()) {
        CallFigure(
            avatar = { AvatarHalo(title, seed = "", avatar = null, ripples = true, reducedMotion = reducedMotion) },
            heading = { CallHeading(title, stringResource(R.string.gcall_ring_title)) },
            actions = { IncomingActions(onDecline = onDecline, onAccept = onAnswer, reducedMotion = reducedMotion) },
        )
    }
}
