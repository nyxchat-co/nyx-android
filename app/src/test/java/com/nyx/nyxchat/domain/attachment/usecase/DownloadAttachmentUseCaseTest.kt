package com.nyx.nyxchat.domain.attachment.usecase

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.constants.ErrorMessages
import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.notification.usecase.RequestNotificationPermissionUseCase
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.usecase.RequireConnectionUseCase
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * [DownloadAttachmentUseCase] (`docs/protocols/attachments.md`, "On the device"): a tap
 * hands the item to the transfer layer, whose download job runs under "Downloading attachment",
 * and asks for the shared flow's first-transfer notification permission; an item that cannot be
 * downloaded asks for nothing.
 */
class DownloadAttachmentUseCaseTest {

    private val transfers: AttachmentTransferRepository = mock()
    private val requestNotificationPermission: RequestNotificationPermissionUseCase = mock()
    private val webSocketRepository: WebSocketRepository = mock {
        onBlocking { awaitConnected(any()) } doReturn true
    }
    private val useCase = DownloadAttachmentUseCase(transfers, requestNotificationPermission, RequireConnectionUseCase(webSocketRepository, mock()))

    @Test
    fun `should hand the tapped item to the transfers, then ask for the first-transfer permission`() = runTest {
        // Given
        whenever(transfers.download(ITEM_ID)).thenReturn(true)
        whenever(requestNotificationPermission.invoke(any())).thenReturn(RequestNotificationPermissionUseCase.Result.NotNeeded)

        // When
        val handed = useCase(DownloadAttachmentParams(ITEM_ID))

        // Then
        assertTrue(handed)
        val order = inOrder(transfers, requestNotificationPermission)
        order.verify(transfers).download(ITEM_ID)
        order.verify(requestNotificationPermission).invoke(RequestNotificationPermissionUseCase.Params(RequestNotificationPermissionUseCase.Trigger.FIRST_TRANSFER))
    }

    @Test
    fun `should ask for nothing when the item cannot be downloaded`() = runTest {
        // Given - already AVAILABLE, EXPIRED, CORRUPT or REFUSED, or gone
        whenever(transfers.download(ITEM_ID)).thenReturn(false)

        // When
        val handed = useCase(DownloadAttachmentParams(ITEM_ID))

        // Then
        assertFalse(handed)
        verify(requestNotificationPermission, never()).invoke(any())
    }

    @Test
    fun `should keep the download when the permission request fails`() = runTest {
        // Given
        whenever(transfers.download(ITEM_ID)).thenReturn(true)
        whenever(requestNotificationPermission.invoke(any())).thenThrow(IllegalStateException("no activity"))

        // When / Then
        assertTrue(useCase(DownloadAttachmentParams(ITEM_ID)))
    }

    @Test
    fun `should say it needs a connection, and hand nothing over, when the socket is down`() = runTest {
        // Given a socket that does not authenticate within the grace
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(false)

        // When / Then the tap fails fast with the banner's message
        val failure = assertThrows(AppError.ActionFailed::class.java) {
            kotlinx.coroutines.runBlocking { useCase(DownloadAttachmentParams(ITEM_ID)) }
        }
        assertEquals(ErrorMessages.Network.NEEDS_CONNECTION, failure.messageResId)
        verify(webSocketRepository).awaitConnected(AppConstants.WebSocket.NETWORK_ACTION_GRACE_MS)
        verify(transfers, never()).download(any())
        verify(requestNotificationPermission, never()).invoke(any())
    }

    private companion object {
        const val ITEM_ID = "item-1"
    }
}
