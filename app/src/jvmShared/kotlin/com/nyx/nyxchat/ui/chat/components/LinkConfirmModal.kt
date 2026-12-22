package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.chat.LinkDetector
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.glassBlur
import com.nyx.nyxchat.ui.components.rememberModalHaze
import com.nyx.nyxchat.ui.security.SecureDialogWindow
import com.nyx.nyxchat.ui.theme.ButtonSize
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
    val modalHaze = rememberModalHaze(hazeState)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
        ),
    ) {
        SecureDialogWindow()

        Box(modifier = modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (modalHaze != null) {
                            Modifier.glassBlur(modalHaze)
                        } else {
                            Modifier
                        },
                    )
                    .background(MaterialTheme.colorScheme.background.copy(alpha = WhistleDefaults.SCRIM_ALPHA))
                    .clickable(onClick = onDismiss),
            )

            LinkConfirmContent(
                url = url,
                onConfirm = onConfirm,
                onDismiss = onDismiss,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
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
    val sheetShape = RoundedCornerShape(
        topStart = Dimensions.modalCornerRadius,
        topEnd = Dimensions.modalCornerRadius,
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(color = MaterialTheme.colorScheme.surface, shape = sheetShape)
            .border(
                width = Dimensions.borderWidthThin,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.BORDER_ALPHA),
                shape = sheetShape,
            )
            .padding(
                horizontal = Dimensions.contentPaddingHorizontal,
                vertical = Dimensions.paddingMedium,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dimensions.textGap),
    ) {
        Text(
            text = stringResource(R.string.chat_link_confirm_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )

        Text(
            text = stringResource(R.string.chat_link_confirm_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )

        Text(
            text = remember(url) { addressWithBoldHost(url) },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )

        Column(
            modifier = Modifier.fillMaxWidth().padding(top = Dimensions.sectionGap - Dimensions.textGap),
            verticalArrangement = Arrangement.spacedBy(Dimensions.buttonGap),
        ) {
            GlassButton(
                text = stringResource(R.string.chat_link_confirm_open),
                onClick = onConfirm,
                fillMaxWidth = true,
                icon = null,
                size = ButtonSize.Medium,
                fitOneLine = true,
            )
            FlatButton(
                text = stringResource(R.string.button_cancel),
                onClick = onDismiss,
                fillMaxWidth = true,
                size = ButtonSize.Medium,
                fitOneLine = true,
            )
        }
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
