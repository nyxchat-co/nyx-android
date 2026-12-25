package com.nyx.nyxchat.ui.gcall

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.call.AVATAR_CENTRE_FRACTION
import com.nyx.nyxchat.ui.call.AvatarHalo
import com.nyx.nyxchat.ui.call.HaloRadius
import com.nyx.nyxchat.ui.call.IncomingActions
import com.nyx.nyxchat.ui.components.rememberMotionReduced
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme

/** A group call's ring on the whole screen, laid out as a 1:1 ring that names nobody, whether the phone is locked or not. */
@Composable
internal fun GroupCallRing(onDecline: () -> Unit, onAnswer: () -> Unit) {
    val title = stringResource(R.string.call_caller_generic)
    val reducedMotion = rememberMotionReduced()
    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(NyxTheme.colors.background).statusBarsPadding()) {
        val avatarTop = maxHeight * AVATAR_CENTRE_FRACTION - HaloRadius
        Column(modifier = Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(avatarTop.coerceAtLeast(0.dp)))
            AvatarHalo(title, seed = "", avatar = null, ripples = true, reducedMotion = reducedMotion)
            Text(text = title, style = MaterialTheme.typography.titleLarge, color = NyxTheme.colors.content)
            Text(
                text = stringResource(R.string.gcall_ring_title),
                style = MaterialTheme.typography.bodyLarge,
                color = NyxTheme.colors.content.copy(alpha = 0.7f),
                modifier = Modifier.padding(top = Dimensions.textGap),
            )
        }
        Box(modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = Dimensions.spacingXLarge)) {
            IncomingActions(onDecline = onDecline, onAccept = onAnswer, reducedMotion = reducedMotion)
        }
    }
}
