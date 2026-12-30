package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.chat.LinkDetector
import com.nyx.nyxchat.ui.components.ConfirmationActions
import com.nyx.nyxchat.ui.components.LocalModalLook
import com.nyx.nyxchat.ui.components.ModalFrame
import com.nyx.nyxchat.ui.components.confirmationSheet
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.whistles.components.WhistleDefaults
import dev.chrisbanes.haze.HazeState

/**
 * Asks before a link opens, in a whistle thread. There a link can come from anyone who got hold of
 * the thread, so nothing opens on a tap alone: the sheet shows the whole address, with the host,
 * which is the part that says where it goes, in bold. Drawn as the other confirmations are: the
 * scrim dismisses, the platform's outside tap does not.
 *
 * @param url what would open.
 */
@Composable
fun LinkConfirmModal(
    url: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    ModalFrame(onDismiss = onDismiss, modifier = modifier, hazeState = hazeState) {
        LinkConfirmContent(
            url = url,
            onConfirm = onConfirm,
            onDismiss = onDismiss,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

/** The sheet of the confirmation without the dialog window: the previewable and testable half. */
@Composable
fun LinkConfirmContent(
    url: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val look = LocalModalLook.current
    Column(
        modifier = modifier
            .confirmationSheet(),
        horizontalAlignment = look.alignment,
        verticalArrangement = Arrangement.spacedBy(Dimensions.textGap),
    ) {
        Text(
            text = stringResource(R.string.chat_link_confirm_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = look.textAlign,
            modifier = Modifier.semantics { heading() },
        )

        Text(
            text = stringResource(R.string.chat_link_confirm_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
            textAlign = look.textAlign,
            modifier = Modifier.fillMaxWidth(),
        )

        Text(
            text = remember(url) { addressWithBoldHost(url) },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = look.textAlign,
            modifier = Modifier.fillMaxWidth(),
        )

        ConfirmationActions(
            confirm = stringResource(R.string.chat_link_confirm_open),
            onConfirm = onConfirm,
            cancel = stringResource(R.string.button_cancel),
            onCancel = onDismiss,
        )
    }
}

/**
 * [url] in full, exactly as it would open, with its host in bold. The host is the one the address
 * really reaches ([LinkDetector.hostRange]), shown as received, but for a host with non-ASCII characters,
 * which shows in its punycode form so a look-alike spelling shows as what it is.
 */
internal fun addressWithBoldHost(url: String): AnnotatedString = buildAnnotatedString {
    val (shown, host) = LinkDetector.displayUrl(url)
    append(shown)
    if (!host.isEmpty()) addStyle(SpanStyle(fontWeight = FontWeight.Bold), host.first, host.last + 1)
}
