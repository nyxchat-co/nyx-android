package com.nyx.nyxchat.ui.chat

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.nyx.nyxchat.utils.logging.Logger

/** Starts what [export] asks for in another app or in the document picker, once, and reports it back. */
@Composable
internal fun ExportLauncher(export: AttachmentExportController, launch: ExportLaunch?) {
    val handoverLauncher = rememberLauncherForActivityResult(export.contracts.handover) { export.onHandoverReturned() }
    val saveLauncher = rememberLauncherForActivityResult(SaveDocumentContract) { uri -> export.onDocumentCreated(uri?.toString()) }

    LaunchedEffect(launch) {
        if (launch == null) return@LaunchedEffect
        try {
            when (launch) {
                is ExportLaunch.Handover -> handoverLauncher.launch(launch.handover)
                is ExportLaunch.Save -> saveLauncher.launch(launch.request)
            }
            export.onLaunched()
        } catch (e: ActivityNotFoundException) {
            Logger.d(TAG, "No app takes the export")
            export.onLaunchFailed()
        }
    }
}

internal object SaveDocumentContract : ActivityResultContract<ExportSaveRequest, Uri?>() {
    override fun createIntent(context: Context, input: ExportSaveRequest): Intent = ActivityResultContracts.CreateDocument(input.mediaType).createIntent(context, input.fileName)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = intent?.takeIf { resultCode == Activity.RESULT_OK }?.data
}

private const val TAG = "AttachmentExport"
