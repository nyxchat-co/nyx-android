package com.nyx.nyxchat.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

/** Asks the user where a save goes and tells [export] the file they picked, or that they picked none. */
@Composable
internal fun ExportLauncher(export: AttachmentExportController, launch: ExportLaunch?) {
    LaunchedEffect(launch) {
        when (launch) {
            null -> return@LaunchedEffect
            is ExportLaunch.Handover -> export.onLaunchFailed()
            is ExportLaunch.Save -> {
                export.onLaunched()
                val picked = withContext(Dispatchers.IO) { pickSaveFile(launch.request.fileName) }
                export.onDocumentCreated(picked?.absolutePath)
            }
        }
    }
}

private fun pickSaveFile(fileName: String): File? {
    val dialog = FileDialog(null as Frame?, "", FileDialog.SAVE)
    dialog.file = fileName
    dialog.isVisible = true
    val name = dialog.file ?: return null
    return File(dialog.directory, name)
}
