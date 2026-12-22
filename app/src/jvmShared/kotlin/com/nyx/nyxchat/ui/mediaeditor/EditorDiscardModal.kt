package com.nyx.nyxchat.ui.mediaeditor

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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.security.SecureDialogWindow
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.whistles.components.WhistleDefaults

/**
 * Asks whether to throw the edits away, when the editor is closed with some (`docs/protocols/attachments.md`). Drawn as the leave-group confirmation is: the scrim and Back keep editing, a stray tap
 * outside the sheet answers nothing, and keeping the edits is the quieter button.
 */
@Composable
internal fun EditorDiscardModal(
    onDiscard: () -> Unit,
    onKeepEditing: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Dialog(
        onDismissRequest = onKeepEditing,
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
                    .background(MaterialTheme.colorScheme.background.copy(alpha = WhistleDefaults.SCRIM_ALPHA))
                    .clickable(onClick = onKeepEditing),
            )

            val sheetShape = RoundedCornerShape(topStart = Dimensions.modalCornerRadius, topEnd = Dimensions.modalCornerRadius)
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(color = MaterialTheme.colorScheme.surface, shape = sheetShape)
                    .border(
                        width = Dimensions.borderWidthThin,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.BORDER_ALPHA),
                        shape = sheetShape,
                    )
                    .padding(horizontal = Dimensions.contentPaddingHorizontal, vertical = Dimensions.paddingMedium),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Dimensions.textGap),
            ) {
                Text(
                    text = stringResource(R.string.editor_discard_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = stringResource(R.string.editor_discard_body),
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
                        text = stringResource(R.string.editor_discard_confirm),
                        onClick = onDiscard,
                        fillMaxWidth = true,
                        icon = null,
                        size = ButtonSize.Medium,
                        fitOneLine = true,
                    )
                    FlatButton(
                        text = stringResource(R.string.editor_discard_keep),
                        onClick = onKeepEditing,
                        fillMaxWidth = true,
                        size = ButtonSize.Medium,
                        fitOneLine = true,
                    )
                }
            }
        }
    }
}
