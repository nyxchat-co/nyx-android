package com.nyx.nyxchat.data.attachments.export

import androidx.core.net.toUri
import com.nyx.nyxchat.data.attachments.view.AttachmentViewException
import com.nyx.nyxchat.domain.attachment.model.ExportAction
import com.nyx.nyxchat.domain.attachment.model.ExportAttachmentResult
import com.nyx.nyxchat.domain.attachment.model.ExportHandover
import com.nyx.nyxchat.domain.attachment.model.ExportOptions
import com.nyx.nyxchat.domain.attachment.model.ExportRefusal
import com.nyx.nyxchat.domain.attachment.repository.AttachmentExportRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [AttachmentExportRepository] over [AttachmentExporter]: the exporter's copy becomes an
 * [ExportHandover] with its URI as text, and each way an export fails an [ExportRefusal], so no
 * data type reaches the domain or the UI. A failure is logged by its reason or type only.
 */
@Singleton
class AttachmentExportRepositoryImpl @Inject constructor(
    private val exporter: AttachmentExporter,
) : AttachmentExportRepository {

    /** Nothing is offered for an item whose content does not open, locked or not ([AttachmentViewException] is one). */
    override suspend fun options(attachmentId: String): ExportOptions = try {
        exporter.options(attachmentId)
    } catch (e: IOException) {
        ExportOptions.NONE
    }

    override suspend fun handOver(attachmentId: String, action: ExportAction): ExportAttachmentResult = refusing {
        val exported = exporter.export(attachmentId, action) ?: return@refusing ExportAttachmentResult.Refused(ExportRefusal.NOT_OFFERED)
        ExportAttachmentResult.HandedOver(ExportHandover(action, exported.uri.toString(), exported.claimedType, exported.displayName))
    }

    override suspend fun save(attachmentId: String, documentUri: String): ExportAttachmentResult = refusing {
        if (exporter.writeTo(attachmentId, documentUri.toUri())) ExportAttachmentResult.Saved else ExportAttachmentResult.Refused(ExportRefusal.NOT_OFFERED)
    }

    override suspend fun finished(handover: ExportHandover) {
        exporter.finished(handover.contentUri.toUri())
    }

    /** [block]'s result, or the refusal its failure stands for. */
    private suspend fun refusing(block: suspend () -> ExportAttachmentResult): ExportAttachmentResult = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: AttachmentViewException) {
        Logger.w(TAG, "Export refused: ${e.reason.name}")
        ExportAttachmentResult.Refused(refusalOf(e.reason))
    } catch (e: IOException) {
        // The type only: a message can name a path
        Logger.w(TAG, "Export failed: ${e.javaClass.simpleName}")
        ExportAttachmentResult.Refused(ExportRefusal.FAILED)
    }

    private fun refusalOf(reason: AttachmentViewException.Reason): ExportRefusal = when (reason) {
        AttachmentViewException.Reason.SESSION_CLOSED -> ExportRefusal.LOCKED
        AttachmentViewException.Reason.MISSING, AttachmentViewException.Reason.NOT_AVAILABLE -> ExportRefusal.NOT_AVAILABLE
        AttachmentViewException.Reason.TYPE_MISMATCH -> ExportRefusal.NOT_OFFERED
        AttachmentViewException.Reason.CORRUPT, AttachmentViewException.Reason.STALLED, AttachmentViewException.Reason.UNDECODABLE -> ExportRefusal.FAILED
    }

    private companion object {
        const val TAG = "AttachmentExport"
    }
}
