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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.WhistleAttachmentWarning
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.glassBlur
import com.nyx.nyxchat.ui.components.rememberModalHaze
import com.nyx.nyxchat.ui.security.SecureDialogWindow
import com.nyx.nyxchat.ui.settings.components.SettingsToggleRow
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.whistles.components.WhistleDefaults
import com.nyx.nyxchat.ui.whistles.whistleAttachmentWarningText
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.delay

/**
 * How long a warning's confirm button stays off after the warning shows. The warnings of one Send
 * follow each other in the same window, their confirm button in the same place, so without it the
 * second tap of a double tap would confirm a warning that was on screen for a frame.
 */
internal const val WHISTLE_CONFIRM_ARM_MS = 500L

/**
 * A warning Send waits on in a whistle thread (`docs/protocols/attachments.md`): the photo warning before the
 * first photo the source sends there, with Cancel and Continue, or the sheet before a document,
 * which names it, says what survives inside it and offers "Keep the original name", with Cancel
 * and Send.
 *
 * Drawn as the export confirmation is, which asks the same kind of question: the scrim dismisses
 * but the platform's outside tap does not, so only the button can mean "go ahead", and staying is
 * the quieter button on the start side. Dismissing sends nothing.
 *
 * @param documentName the provider's name of the document the sheet is for, or null when it names
 *   nothing; unused by the photo warning
 * @param keepOriginalName the document sheet's choice, off by default
 * @param stepKey which warning of the Send this is, different for each one in a row; see
 *   [WhistleAttachmentWarningContent]
 */
@Composable
fun WhistleAttachmentWarningModal(
    warning: WhistleAttachmentWarning,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    documentName: String? = null,
    keepOriginalName: Boolean = false,
    onKeepOriginalNameChange: (Boolean) -> Unit = {},
    stepKey: Any? = null,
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

            WhistleAttachmentWarningContent(
                warning = warning,
                onConfirm = onConfirm,
                onDismiss = onDismiss,
                documentName = documentName,
                keepOriginalName = keepOriginalName,
                onKeepOriginalNameChange = onKeepOriginalNameChange,
                stepKey = stepKey,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

/**
 * The sheet of the warning without the dialog window: the previewable and testable half. A
 * document's sheet names the document first, so a selection of several reads apart, and adds the
 * "Keep the original name" switch under the warning; its button is Send. The photo warning has the
 * warning alone, and Continue. A voice note's warning is shown on its chip instead and never asks.
 *
 * The confirm button turns on [WHISTLE_CONFIRM_ARM_MS] after the sheet shows, and again after each
 * change of [stepKey], so every warning is on screen before it can be confirmed. Cancel is
 * on from the start. A preview draws the button on.
 *
 * @param stepKey which warning of the Send this is, different for each one in a row; the name
 *   choice changing keeps it, so turning the switch leaves Send on
 */
@Composable
fun WhistleAttachmentWarningContent(
    warning: WhistleAttachmentWarning,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    documentName: String? = null,
    keepOriginalName: Boolean = false,
    onKeepOriginalNameChange: (Boolean) -> Unit = {},
    stepKey: Any? = null,
) {
    val inspectionMode = LocalInspectionMode.current
    var armed by remember(stepKey) { mutableStateOf(inspectionMode) }
    LaunchedEffect(stepKey) {
        delay(WHISTLE_CONFIRM_ARM_MS)
        armed = true
    }

    val sheetShape = RoundedCornerShape(
        topStart = Dimensions.modalCornerRadius,
        topEnd = Dimensions.modalCornerRadius,
    )
    val isDocument = warning == WhistleAttachmentWarning.DOCUMENT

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
        if (isDocument) {
            Text(
                text = documentName?.takeIf { it.isNotBlank() } ?: stringResource(R.string.attachment_preview_file),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Text(
            text = stringResource(whistleAttachmentWarningText(warning)),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )

        // A photo's warning points at the editor, where a face or a name can be blurred away
        if (warning == WhistleAttachmentWarning.PHOTO) {
            Text(
                text = stringResource(R.string.attachment_whistle_warning_edit_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (isDocument) {
            SettingsToggleRow(
                label = stringResource(R.string.attachment_whistle_keep_name),
                checked = keepOriginalName,
                onCheckedChange = onKeepOriginalNameChange,
                onToggleLabel = stringResource(R.string.attachment_whistle_keep_name),
                toggleStateDescription = stringResource(
                    if (keepOriginalName) R.string.attachment_whistle_keep_name_state_on else R.string.attachment_whistle_keep_name_state_off,
                ),
                supportingText = stringResource(R.string.attachment_whistle_keep_name_supporting),
            )
        }

        Column(
            modifier = Modifier.fillMaxWidth().padding(top = Dimensions.sectionGap - Dimensions.textGap),
            verticalArrangement = Arrangement.spacedBy(Dimensions.buttonGap),
        ) {
            GlassButton(
                text = stringResource(if (isDocument) R.string.attachment_whistle_warning_send else R.string.attachment_whistle_warning_continue),
                onClick = onConfirm,
                fillMaxWidth = true,
                enabled = armed,
                icon = null,
                size = ButtonSize.Medium,
                fitOneLine = true,
            )
            FlatButton(
                text = stringResource(R.string.attachment_whistle_warning_cancel),
                onClick = onDismiss,
                fillMaxWidth = true,
                size = ButtonSize.Medium,
                fitOneLine = true,
            )
        }
    }
}
