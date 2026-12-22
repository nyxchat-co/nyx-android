package com.nyx.nyxchat.domain.attachment.usecase

import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

/**
 * Stopping a download from the ring on its bubble (`docs/protocols/attachments.md`, "On the device") hands the item to the
 * transfer layer and reports whether a download was there to stop.
 */
class CancelAttachmentDownloadUseCaseTest {

    private val transfers: AttachmentTransferRepository = mock()
    private val useCase = CancelAttachmentDownloadUseCase(transfers)

    @Test
    fun `should stop the download through the transfer layer while the item is downloading`() = runTest {
        whenever(transfers.stopDownload("item-1")).thenReturn(true)

        assertTrue(useCase("item-1"))
        verify(transfers).stopDownload("item-1")
    }

    @Test
    fun `should report nothing stopped when the item is not downloading`() = runTest {
        whenever(transfers.stopDownload("item-1")).thenReturn(false)

        assertFalse(useCase("item-1"))
    }

    @Test
    fun `should touch nothing for a blank id`() = runTest {
        assertFalse(useCase("  "))
        verifyNoInteractions(transfers)
    }
}
