package com.nyx.nyxchat.domain.attachment.usecase

import com.nyx.nyxchat.domain.attachment.model.ExportAction
import com.nyx.nyxchat.domain.attachment.model.ExportAttachmentRequest
import com.nyx.nyxchat.domain.attachment.model.ExportAttachmentResult
import com.nyx.nyxchat.domain.attachment.model.ExportHandover
import com.nyx.nyxchat.domain.attachment.model.ExportOptions
import com.nyx.nyxchat.domain.attachment.model.ExportRefusal
import com.nyx.nyxchat.domain.attachment.model.ExportWarning
import com.nyx.nyxchat.domain.attachment.repository.AttachmentExportRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

/**
 * [ExportAttachmentUseCase] (`docs/protocols/attachments.md`, "On the device"): each request goes to the export repository
 * as the domain model, and a hand-off asked for "Save to device" is refused before anything is
 * decrypted.
 */
class ExportAttachmentUseCaseTest {

    private val exports: AttachmentExportRepository = mock()
    private val useCase = ExportAttachmentUseCase(exports)

    @Test
    fun `should answer what the item offers`() = runTest {
        val options = ExportOptions(setOf(ExportAction.SAVE, ExportAction.OPEN_WITH, ExportAction.SHARE), ExportWarning.OTHER_APP)
        whenever(exports.options(ITEM_ID)).thenReturn(options)

        assertEquals(ExportAttachmentResult.Offered(options), useCase(ExportAttachmentRequest.Options(ITEM_ID)))
    }

    @Test
    fun `should hand an item off for open with and share`() = runTest {
        listOf(ExportAction.OPEN_WITH, ExportAction.SHARE).forEach { action ->
            val handedOver = ExportAttachmentResult.HandedOver(handover(action))
            whenever(exports.handOver(ITEM_ID, action)).thenReturn(handedOver)

            assertEquals("$action", handedOver, useCase(ExportAttachmentRequest.HandOver(ITEM_ID, action)))
        }
    }

    @Test
    fun `should refuse a hand-off for save before the repository decrypts anything`() = runTest {
        val result = useCase(ExportAttachmentRequest.HandOver(ITEM_ID, ExportAction.SAVE))

        assertEquals(ExportAttachmentResult.Refused(ExportRefusal.NOT_OFFERED), result)
        verifyNoInteractions(exports)
    }

    @Test
    fun `should save into the user's document and pass the repository's refusal on`() = runTest {
        whenever(exports.save(ITEM_ID, DOCUMENT)).thenReturn(ExportAttachmentResult.Saved)
        assertEquals(ExportAttachmentResult.Saved, useCase(ExportAttachmentRequest.Save(ITEM_ID, DOCUMENT)))

        whenever(exports.save(ITEM_ID, DOCUMENT)).thenReturn(ExportAttachmentResult.Refused(ExportRefusal.LOCKED))
        assertEquals(ExportAttachmentResult.Refused(ExportRefusal.LOCKED), useCase(ExportAttachmentRequest.Save(ITEM_ID, DOCUMENT)))
    }

    @Test
    fun `should end the hand-off when the other app returns`() = runTest {
        val handover = handover(ExportAction.OPEN_WITH)

        val result = useCase(ExportAttachmentRequest.Finished(handover))

        assertEquals(ExportAttachmentResult.Finished, result)
        verify(exports).finished(handover)
    }

    @Test
    fun `should keep the URI, the type and the name out of the models' strings`() = runTest {
        val text = listOf(handover(ExportAction.SHARE), ExportAttachmentRequest.Save(ITEM_ID, DOCUMENT), ExportAttachmentRequest.Finished(handover(ExportAction.SHARE)))
            .joinToString { it.toString() }

        listOf("content://", "report.pdf", "application/pdf", DOCUMENT).forEach { secret -> assertFalse(secret, secret in text) }
    }

    private fun handover(action: ExportAction) = ExportHandover(action, "content://com.nyx.nyxchat.export/export/a.pdf", "application/pdf", "report.pdf")

    private companion object {
        const val ITEM_ID = "item-1"
        const val DOCUMENT = "content://com.android.providers.downloads.documents/document/42"
    }
}
