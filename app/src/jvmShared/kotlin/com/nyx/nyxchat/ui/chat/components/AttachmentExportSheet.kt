package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.ExportAction
import com.nyx.nyxchat.ui.chat.AttachmentUi
import com.nyx.nyxchat.ui.chat.ExportMenuUi
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.ChatMenuItem
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions
import dev.chrisbanes.haze.HazeState

/**
 * The export menu of an item (`docs/protocols/attachments.md`, "On the device"): "Open with…", "Share…" and "Save to
 * device", as far as the item offers them, as rows of the same sheet the chat menu and the attach
 * sheet use. The sheet is titled by the item: a file by its name, anything else by its kind.
 */
@Composable
fun AttachmentExportSheet(
    menu: ExportMenuUi,
    onAction: (ExportAction) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    BottomSheetModal(
        title = exportMenuTitle(menu.item),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
    ) {
        AttachmentExportSheetContent(actions = menu.actions, onAction = onAction)
    }
}

/**
 * The entries, without the sheet chrome: the previewable and testable half. The inset matches the
 * attach sheet's, so the two sheets line up.
 */
@Composable
fun AttachmentExportSheetContent(
    actions: List<ExportAction>,
    onAction: (ExportAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.paddingSmall),
    ) {
        actions.forEach { action ->
            when (action) {
                ExportAction.OPEN_WITH -> ChatMenuItem(
                    label = stringResource(R.string.attachment_export_open_with),
                    icon = NyxIcons.ExternalLink,
                    onClick = { onAction(action) },
                )
                ExportAction.SHARE -> ChatMenuItem(
                    label = stringResource(R.string.attachment_export_share),
                    icon = NyxIcons.Share,
                    onClick = { onAction(action) },
                )
                ExportAction.SAVE -> ChatMenuItem(
                    label = stringResource(R.string.attachment_export_save),
                    icon = NyxIcons.DeviceFloppy,
                    onClick = { onAction(action) },
                )
            }
        }
    }
}

/** A file's name, or "Photo", "Video", "Voice message" or "File" by the kind the item shows as. */
@Composable
internal fun exportMenuTitle(item: AttachmentUi): String = item.name ?: when (item.kind) {
    AttachmentKind.IMAGE -> stringResource(R.string.attachment_preview_photo)
    AttachmentKind.VIDEO -> stringResource(R.string.attachment_preview_video)
    AttachmentKind.VOICE -> stringResource(R.string.attachment_preview_voice)
    AttachmentKind.FILE -> stringResource(R.string.attachment_preview_file)
}
