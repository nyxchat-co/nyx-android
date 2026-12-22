package com.nyx.nyxchat.data.attachments.export

import android.net.Uri
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.view.AttachmentViewException
import com.nyx.nyxchat.domain.attachment.model.ExportAction
import com.nyx.nyxchat.domain.attachment.model.ExportAttachmentResult
import com.nyx.nyxchat.domain.attachment.model.ExportHandover
import com.nyx.nyxchat.domain.attachment.model.ExportOptions
import com.nyx.nyxchat.domain.attachment.model.ExportRefusal
import com.nyx.nyxchat.domain.attachment.model.ExportWarning
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * [AttachmentExportRepositoryImpl]: the exporter's copy becomes the domain's [ExportHandover], its
 * URI as text, and each way an export fails becomes an [ExportRefusal], so no data type reaches
 * the domain or the UI.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class AttachmentExportRepositoryImplTest {

    private val exporter: AttachmentExporter = mock()
    private val repository = AttachmentExportRepositoryImpl(exporter)

    @Test
    fun `should hand off the exporter's copy as the domain model`() = runTest {
        whenever(exporter.export(ITEM, ExportAction.OPEN_WITH)).thenReturn(ExportedFile(URI, PDF, "report.pdf"))

        val result = repository.handOver(ITEM, ExportAction.OPEN_WITH)

        assertEquals(ExportAttachmentResult.HandedOver(ExportHandover(ExportAction.OPEN_WITH, URI.toString(), PDF, "report.pdf")), result)
    }

    @Test
    fun `should refuse what the exporter does not offer`() = runTest {
        whenever(exporter.export(ITEM, ExportAction.SHARE)).thenReturn(null)
        whenever(exporter.writeTo(ITEM, DOCUMENT)).thenReturn(false)

        assertEquals(ExportAttachmentResult.Refused(ExportRefusal.NOT_OFFERED), repository.handOver(ITEM, ExportAction.SHARE))
        assertEquals(ExportAttachmentResult.Refused(ExportRefusal.NOT_OFFERED), repository.save(ITEM, DOCUMENT.toString()))
    }

    @Test
    fun `should refuse by why the content did not open`() = runTest {
        val reasons = mapOf(
            AttachmentViewException.Reason.SESSION_CLOSED to ExportRefusal.LOCKED,
            AttachmentViewException.Reason.MISSING to ExportRefusal.NOT_AVAILABLE,
            AttachmentViewException.Reason.NOT_AVAILABLE to ExportRefusal.NOT_AVAILABLE,
            AttachmentViewException.Reason.CORRUPT to ExportRefusal.FAILED,
        )
        reasons.forEach { (reason, refusal) ->
            // A fresh exporter each time: stubbing a call again would run the earlier stub, which throws
            val failing: AttachmentExporter = mock()
            val refusing = AttachmentExportRepositoryImpl(failing)
            whenever(failing.export(ITEM, ExportAction.OPEN_WITH)).doAnswer { throw AttachmentViewException(reason) }
            whenever(failing.writeTo(ITEM, DOCUMENT)).doAnswer { throw AttachmentViewException(reason) }

            assertEquals("$reason", ExportAttachmentResult.Refused(refusal), refusing.handOver(ITEM, ExportAction.OPEN_WITH))
            assertEquals("$reason", ExportAttachmentResult.Refused(refusal), refusing.save(ITEM, DOCUMENT.toString()))
        }
    }

    @Test
    fun `should refuse a copy or a document that could not be written`() = runTest {
        whenever(exporter.export(ITEM, ExportAction.OPEN_WITH)).doAnswer { throw IOException("No space left on device") }
        whenever(exporter.writeTo(ITEM, DOCUMENT)).doAnswer { throw IOException("No stream for the document") }

        assertEquals(ExportAttachmentResult.Refused(ExportRefusal.FAILED), repository.handOver(ITEM, ExportAction.OPEN_WITH))
        assertEquals(ExportAttachmentResult.Refused(ExportRefusal.FAILED), repository.save(ITEM, DOCUMENT.toString()))
    }

    @Test
    fun `should let a cancellation through`() = runTest {
        whenever(exporter.export(ITEM, ExportAction.OPEN_WITH)).doAnswer { throw CancellationException("left the chat") }

        val failure = runCatching { repository.handOver(ITEM, ExportAction.OPEN_WITH) }.exceptionOrNull()

        assertTrue(failure is CancellationException)
    }

    @Test
    fun `should save into the document named by its URI text`() = runTest {
        whenever(exporter.writeTo(ITEM, DOCUMENT)).thenReturn(true)

        assertEquals(ExportAttachmentResult.Saved, repository.save(ITEM, DOCUMENT.toString()))
    }

    @Test
    fun `should offer what the exporter decides, and nothing when the content does not open`() = runTest {
        val offered = ExportOptions(setOf(ExportAction.SAVE, ExportAction.SHARE), ExportWarning.NONE)
        whenever(exporter.options(ITEM)).thenReturn(offered)
        assertEquals(offered, repository.options(ITEM))

        whenever(exporter.options(ITEM)).doAnswer { throw AttachmentViewException(AttachmentViewException.Reason.SESSION_CLOSED) }
        assertEquals(ExportOptions.NONE, repository.options(ITEM))
    }

    @Test
    fun `should end the hand-off by its URI`() = runTest {
        repository.finished(ExportHandover(ExportAction.SHARE, URI.toString(), PDF, "report.pdf"))

        verify(exporter).finished(URI)
    }

    private companion object {
        const val ITEM = "item-1"
        const val PDF = "application/pdf"
        val URI: Uri = Uri.parse("content://com.nyx.nyxchat.export/export/0e5b7a52-0d3c-4a43-a0a6-6b5f7d0a3c11.pdf")
        val DOCUMENT: Uri = Uri.parse("content://com.android.providers.downloads.documents/document/42")
    }
}
