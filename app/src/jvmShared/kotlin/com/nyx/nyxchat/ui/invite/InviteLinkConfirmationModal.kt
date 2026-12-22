package com.nyx.nyxchat.ui.invite

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.glassBlur
import com.nyx.nyxchat.ui.components.rememberModalHaze
import com.nyx.nyxchat.ui.platform.isolateBidi
import com.nyx.nyxchat.ui.security.SecureDialogWindow
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.whistles.components.WhistleDefaults

/**
 * "Add <name>?" for an invite link opened from outside. Nothing has gone to the mediator when it
 * shows: Add starts the same flow as scanning the code, Cancel forgets the link. The scrim
 * dismisses but the platform's outside tap does not, so a stray tap cannot answer it. The name is
 * the inviter's, as their code carries it.
 */
@Composable
fun InviteLinkConfirmationModal(
    name: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val modalHaze = rememberModalHaze(null)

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

            InviteLinkConfirmationContent(
                name = name,
                onConfirm = onConfirm,
                onDismiss = onDismiss,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

/** The sheet without the dialog window: the previewable and testable half. */
@Composable
fun InviteLinkConfirmationContent(
    name: String,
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
            .widthIn(max = Dimensions.contentMaxWidth)
            .fillMaxWidth()
            .background(color = MaterialTheme.colorScheme.surface, shape = sheetShape)
            .border(
                width = Dimensions.borderWidthThin,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.BORDER_ALPHA),
                shape = sheetShape,
            )
            .verticalScroll(rememberScrollState())
            .padding(
                horizontal = Dimensions.contentPaddingHorizontal,
                vertical = Dimensions.paddingXLarge,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dimensions.textGap),
    ) {
        Text(
            text = stringResource(R.string.invite_link_confirm_title, isolateBidi(name)),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )

        Text(
            text = stringResource(R.string.invite_link_confirm_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )

        Column(
            modifier = Modifier.fillMaxWidth().padding(top = Dimensions.sectionGap - Dimensions.textGap),
            verticalArrangement = Arrangement.spacedBy(Dimensions.buttonGap),
        ) {
            GlassButton(
                text = stringResource(R.string.invite_link_confirm_add),
                onClick = onConfirm,
                fillMaxWidth = true,
                icon = null,
                size = ButtonSize.Medium,
                fitOneLine = true,
            )
            FlatButton(
                text = stringResource(R.string.invite_modal_cancel),
                onClick = onDismiss,
                fillMaxWidth = true,
                size = ButtonSize.Medium,
                fitOneLine = true,
            )
        }
    }
}
