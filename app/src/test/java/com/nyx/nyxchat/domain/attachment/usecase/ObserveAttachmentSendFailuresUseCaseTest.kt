package com.nyx.nyxchat.domain.attachment.usecase

import com.nyx.nyxchat.domain.attachment.model.AttachmentSendFailure
import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * The reasons attachment messages failed (`docs/protocols/attachments.md`) reach a chat as the transfer
 * layer records them, with nothing added or dropped on the way.
 */
class ObserveAttachmentSendFailuresUseCaseTest {

    private val transfers: AttachmentTransferRepository = mock()
    private val useCase = ObserveAttachmentSendFailuresUseCase(transfers)

    @Test
    fun `should hand out the transfer layer's failures as they stand`() = runTest {
        val failures = MutableStateFlow(mapOf("message-1" to AttachmentSendFailure.DAILY_LIMIT))
        whenever(transfers.sendFailures).thenReturn(failures)

        assertEquals(mapOf("message-1" to AttachmentSendFailure.DAILY_LIMIT), useCase().first())

        failures.value = emptyMap()
        assertEquals(emptyMap<String, AttachmentSendFailure>(), useCase().first())
    }
}
