package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.AttachmentImageRef
import com.nyx.nyxchat.ui.chat.AttachmentUi
import com.nyx.nyxchat.ui.components.rememberMotionReduced
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions

/**
 * The picture of an image item: a still as it is, an animated one playing and looping in place.
 *
 * Leaving the composition stops an animation, so one scrolled out of the list or paged away from
 * in the viewer is paused. With animations turned off in the system (the animator duration scale
 * is 0) it shows its first frame under a play badge, and plays once the badge is tapped.
 */
@Composable
internal fun AttachmentPicture(
    item: AttachmentUi,
    ref: AttachmentImageRef,
    contentDescription: String?,
    contentScale: ContentScale,
    onBubble: Color,
    modifier: Modifier = Modifier,
    onSuccess: () -> Unit = {},
    onError: (message: String?) -> Unit = {},
) {
    if (!item.animated) {
        AttachmentImage(model = ref, contentDescription = contentDescription, modifier = modifier, contentScale = contentScale, onSuccess = onSuccess, onError = onError)
        return
    }
    val reduced = rememberMotionReduced()
    var played by remember(item.id) { mutableStateOf(false) }
    val playing = !reduced || played
    Box(modifier = modifier) {
        AttachmentImage(
            model = AttachmentImageRef.animated(ref.attachmentId, playing),
            contentDescription = contentDescription,
            modifier = Modifier.fillMaxSize(),
            contentScale = contentScale,
            onSuccess = onSuccess,
            onError = onError,
        )
        if (!playing) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(Dimensions.minTouchTarget)
                    .background(onBubble.copy(alpha = AttachmentBubbleDefaults.CONTROL_ALPHA), CircleShape)
                    .clickable { played = true }
                    .semantics { role = Role.Button },
                contentAlignment = Alignment.Center,
            ) {
                NyxIcon(
                    glyph = NyxIcons.PlayerPlay,
                    contentDescription = stringResource(R.string.attachment_action_play_animation),
                    tint = onBubble,
                    modifier = Modifier.size(Dimensions.attachmentOverlayIconSize),
                )
            }
        }
    }
}
