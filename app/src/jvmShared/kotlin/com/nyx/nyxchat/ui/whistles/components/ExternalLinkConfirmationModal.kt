package com.nyx.nyxchat.ui.whistles.components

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.glassBlur
import com.nyx.nyxchat.ui.components.rememberModalHaze
import com.nyx.nyxchat.ui.security.SecureDialogWindow
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import dev.chrisbanes.haze.HazeState

/**
 * Warns before a directory link leaves the app.
 *
 * A policy page or a website belongs to the organisation, not to Nyx. Opening one hands that
 * organisation's own server — and everyone on the path to it — the source's IP address at a
 * moment that correlates precisely with reading about them. Nyx cannot hide that, so the only
 * honest thing is to say so first and let the source decide.
 *
 * The URL is shown in full. It is public directory data, and a source deciding whether to expose
 * their address deserves to see where to.
 *
 * `dismissOnClickOutside` is off so the platform cannot dismiss this on any stray touch, but the
 * scrim itself is clickable and dismisses. That is deliberate and one-directional: tapping outside
 * can only ever mean "stay in the app", never "open the link". The consequential answer has to be
 * the button.
 */
@Composable
fun ExternalLinkConfirmationModal(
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
                    .background(
                        MaterialTheme.colorScheme.background.copy(alpha = WhistleDefaults.SCRIM_ALPHA),
                    )
                    .clickable(onClick = onDismiss),
            )

            val sheetShape = RoundedCornerShape(
                topStart = Dimensions.modalCornerRadius,
                topEnd = Dimensions.modalCornerRadius,
            )

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(color = MaterialTheme.colorScheme.surface, shape = sheetShape)
                    .border(
                        width = Dimensions.borderWidthThin,
                        color = MaterialTheme.colorScheme.onSurface.copy(
                            alpha = WhistleDefaults.BORDER_ALPHA,
                        ),
                        shape = sheetShape,
                    )
                    .padding(
                        horizontal = Dimensions.contentPaddingHorizontal,
                        vertical = Dimensions.paddingXLarge,
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Dimensions.textGap),
            ) {
                Text(
                    text = stringResource(R.string.whistles_external_link_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )

                Text(
                    text = stringResource(R.string.whistles_external_link_body, url),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(
                        alpha = WhistleDefaults.SECONDARY_ALPHA,
                    ),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )

                Column(
                    modifier = Modifier.fillMaxWidth().padding(top = Dimensions.sectionGap - Dimensions.textGap),
                    verticalArrangement = Arrangement.spacedBy(Dimensions.buttonGap),
                ) {
                    GlassButton(
                        text = stringResource(R.string.whistles_external_link_confirm),
                        onClick = onConfirm,
                        fillMaxWidth = true,
                        icon = null,
                        size = ButtonSize.Medium,
                        fitOneLine = true,
                    )
                    FlatButton(
                        text = stringResource(R.string.whistles_external_link_cancel),
                        onClick = onDismiss,
                        fillMaxWidth = true,
                        size = ButtonSize.Medium,
                        fitOneLine = true,
                    )
                }
            }
        }
    }
}
