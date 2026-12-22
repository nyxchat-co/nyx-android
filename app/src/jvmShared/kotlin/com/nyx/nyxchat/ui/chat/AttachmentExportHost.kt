package com.nyx.nyxchat.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.ui.chat.components.AttachmentExportSheet
import com.nyx.nyxchat.ui.chat.components.ExportConfirmationModal
import com.nyx.nyxchat.ui.chat.components.ExportPreparingIndicator
import dev.chrisbanes.haze.HazeState

/**
 * The screen's half of an export (`docs/protocols/attachments.md`, "On the device"), for the chat and the viewer alike: the
 * menu and the confirmation while [export] has them up, and the two launchers, registered here
 * where the activity result contracts live. What [export] asks to start is started once and
 * reported; the result goes back to [export], which a rotation keeps with its ViewModel, so a
 * result that comes back to a recreated screen still finds its hand-off or its save.
 *
 * The host tells [export] whether the screen is resumed, so nothing starts in another app once the
 * user has left the screen, and shows while a copy or a save is being prepared.
 */
@Composable
fun AttachmentExportHost(
    export: AttachmentExportController,
    hazeState: HazeState? = null,
) {
    val state by export.state.collectAsStateWithLifecycle()

    LifecycleResumeEffect(export) {
        export.onScreenActive(true)
        onPauseOrDispose { export.onScreenActive(false) }
    }

    ExportLauncher(export, state.launch)

    if (state.preparing) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            ExportPreparingIndicator()
        }
    }

    state.menu?.let { menu ->
        AttachmentExportSheet(
            menu = menu,
            onAction = export::choose,
            onDismiss = export::dismissMenu,
            hazeState = hazeState,
        )
    }

    state.confirmation?.let { confirmation ->
        ExportConfirmationModal(
            action = confirmation.action,
            warning = confirmation.warning,
            onConfirm = export::confirm,
            onDismiss = export::dismissConfirmation,
            hazeState = hazeState,
        )
    }
}

/**
 * SAF `CreateDocument` for a save: the type and the suggested name of what the item's bytes are
 * (`docs/protocols/attachments.md`, "Descriptor: `navia-media/1.0/attachment`") come with each request, where
 * [ActivityResultContracts.CreateDocument] fixes the type when it is built. The result is the
 * document the user created, or null when they backed out.
 */
