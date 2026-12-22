package com.nyx.nyxchat.data.attachments.export

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.net.toUri
import com.nyx.nyxchat.domain.attachment.model.ExportAction
import com.nyx.nyxchat.domain.attachment.model.ExportHandover

/**
 * The intents that hand a copy from [ExportDirectory] to another app (`docs/protocols/attachments.md`, "On the device").
 * Each grants read access to the copy for that one intent, `FLAG_GRANT_READ_URI_PERMISSION` and
 * no other flag: no write, no persistable or prefix grant. Each carries the claimed type, which
 * [ExportPolicy] allowed, never the sniffed one.
 */
object ExportIntents {

    /** "Open with": `ACTION_VIEW` of [uri] as [claimedType], with no extra. */
    fun openWith(uri: Uri, claimedType: String): Intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, claimedType)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    /**
     * "Share": `ACTION_SEND` of [uri] as [claimedType], its only extra `EXTRA_STREAM`: no text, no
     * subject, no title. The clip data names the same URI, so the grant reaches the target through
     * a chooser too.
     */
    fun share(uri: Uri, claimedType: String): Intent = Intent(Intent.ACTION_SEND)
        .setType(claimedType)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .apply { clipData = ClipData.newRawUri(null, uri) }
}

/**
 * How the UI starts an [ExportHandover] and learns that the other app returned, without a data
 * type: "Open with" as [ExportIntents.openWith], "Share" through the system chooser over
 * [ExportIntents.share], with no title. The result is only that the app returned; the UI then
 * reports the hand-off finished, and its copy goes.
 */
object ExportHandoverContract : ActivityResultContract<ExportHandover, Unit>() {

    override fun createIntent(context: Context, input: ExportHandover): Intent {
        val uri = input.contentUri.toUri()
        return when (input.action) {
            ExportAction.OPEN_WITH -> ExportIntents.openWith(uri, input.mediaType)
            ExportAction.SHARE -> Intent.createChooser(ExportIntents.share(uri, input.mediaType), null)
            ExportAction.SAVE -> throw IllegalArgumentException("Save to device is no hand-off")
        }
    }

    override fun parseResult(resultCode: Int, intent: Intent?) = Unit
}
