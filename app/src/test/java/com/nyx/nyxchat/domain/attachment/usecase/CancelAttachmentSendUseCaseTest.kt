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
 * Cancelling an attachment message from its bubble (`docs/protocols/attachments.md`, "On the device") hands the
 * message to the transfer layer and reports whether anything was there to cancel.
 */
class CancelAttachmentSendUseCaseTest {

    private val transfers: AttachmentTransferRepository = mock()
    private val useCase = CancelAttachmentSendUseCase(transfers)

    @Test
    fun `should cancel through the transfer layer when the message is still being sent`() = runTest {
        whenever(transfers.cancel("message-1")).thenReturn(true)

        assertTrue(useCase("message-1"))
        verify(transfers).cancel("message-1")
    }

    @Test
    fun `should report nothing cancelled when the message already left`() = runTest {
        whenever(transfers.cancel("message-1")).thenReturn(false)

        assertFalse(useCase("message-1"))
    }

    @Test
    fun `should touch nothing for a blank id`() = runTest {
        assertFalse(useCase("  "))
        verifyNoInteractions(transfers)
    }
}
