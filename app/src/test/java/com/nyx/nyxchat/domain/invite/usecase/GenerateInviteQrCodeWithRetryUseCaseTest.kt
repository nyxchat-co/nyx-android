package com.nyx.nyxchat.domain.invite.usecase

import android.util.Log
import com.nyx.nyxchat.domain.invite.InviteKeyUnavailableException
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.qr.QrCodeRenderer
import com.nyx.nyxchat.domain.qr.QrMatrix
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.usecase.RequireConnectionUseCase
import com.nyx.nyxchat.util.LogCapture
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.BitSet

/**
 * Unit tests for [GenerateInviteQrCodeWithRetryUseCase]: retry count, linear backoff on virtual
 * time, the type of the last failed attempt's error, and logs free of names and error text.
 */
class GenerateInviteQrCodeWithRetryUseCaseTest {

    private val inviteRepository: InviteRepository = mock()
    private val qrCodeRenderer: QrCodeRenderer = mock()
    private val matrix = QrMatrix(1, BitSet())
    private val webSocketRepository: WebSocketRepository = mock { onBlocking { awaitConnected(any()) } doReturn true }
    private val useCase = GenerateInviteQrCodeWithRetryUseCase(inviteRepository, qrCodeRenderer, RequireConnectionUseCase(webSocketRepository, mock()), com.nyx.nyxchat.domain.devices.rootAccess())

    @Test
    fun `needs a connection at once, without spending its retries, when the socket is down`() = runTest {
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(false)

        val result = useCase(CONTACT)

        assertTrue(result is GenerateInviteQrCodeWithRetryUseCase.Result.NeedsConnection)
        verify(inviteRepository, never()).generateInviteLink(any())
        assertEquals(0L, currentTime)
    }

    @Test
    fun `link and render succeed on the first attempt`() = runTest {
        whenever(inviteRepository.generateInviteLink(CONTACT)).thenReturn(Result.success(LINK))
        whenever(qrCodeRenderer.render(LINK, QR_SIZE_PX)).thenReturn(matrix)

        val result = useCase(CONTACT)

        assertTrue(result is GenerateInviteQrCodeWithRetryUseCase.Result.Success)
        result as GenerateInviteQrCodeWithRetryUseCase.Result.Success
        assertSame(matrix, result.qrCode)
        assertEquals(LINK, result.qrData)
        verify(inviteRepository, times(1)).generateInviteLink(CONTACT)
        assertEquals(0L, currentTime)
    }

    @Test
    fun `link fails twice then succeeds on the third attempt after linear backoff`() = runTest {
        whenever(inviteRepository.generateInviteLink(CONTACT))
            .thenReturn(Result.failure(IllegalStateException("offline")))
            .thenReturn(Result.failure(IllegalStateException("offline")))
            .thenReturn(Result.success(LINK))
        whenever(qrCodeRenderer.render(LINK, QR_SIZE_PX)).thenReturn(matrix)

        val result = useCase(CONTACT)

        assertTrue(result is GenerateInviteQrCodeWithRetryUseCase.Result.Success)
        verify(inviteRepository, times(3)).generateInviteLink(CONTACT)
        // 1 000 ms after attempt 1, 2 000 ms after attempt 2.
        assertEquals(3_000L, currentTime)
    }

    @Test
    fun `render failing on every attempt returns Error naming the render failure's type`() = runTest {
        whenever(inviteRepository.generateInviteLink(CONTACT)).thenReturn(Result.success(LINK))
        whenever(qrCodeRenderer.render(LINK, QR_SIZE_PX)).thenThrow(IllegalArgumentException("encode failed for $LINK"))

        val result = useCase(CONTACT)

        assertEquals(
            GenerateInviteQrCodeWithRetryUseCase.Result.Error(errorType = "IllegalArgumentException", attemptsUsed = 3),
            result,
        )
        verify(qrCodeRenderer, times(3)).render(LINK, QR_SIZE_PX)
        // The last attempt returns without a trailing delay.
        assertEquals(3_000L, currentTime)
    }

    @Test
    fun `link failure on every attempt honours a custom maxRetries and skips rendering`() = runTest {
        whenever(inviteRepository.generateInviteLink(CONTACT))
            .thenReturn(Result.failure(IllegalStateException("mediator down for did:peer:2.EzOurs")))

        val result = useCase(CONTACT, maxRetries = 2)

        assertEquals(
            GenerateInviteQrCodeWithRetryUseCase.Result.Error(errorType = "IllegalStateException", attemptsUsed = 2),
            result,
        )
        verify(inviteRepository, times(2)).generateInviteLink(CONTACT)
        verify(qrCodeRenderer, never()).render(any(), any())
    }

    @Test
    fun `a refusal of the invite key is not retried, permanent or not`() = runTest {
        whenever(inviteRepository.generateInviteLink(CONTACT)).thenReturn(Result.failure(InviteKeyUnavailableException(permanent = true)))

        val refused = useCase(CONTACT)

        assertEquals(GenerateInviteQrCodeWithRetryUseCase.Result.Error(errorType = "InviteKeyUnavailableException", attemptsUsed = 1), refused)
        verify(inviteRepository, times(1)).generateInviteLink(CONTACT)

        whenever(inviteRepository.generateInviteLink(CONTACT)).thenReturn(Result.failure(InviteKeyUnavailableException(permanent = false)))
        val transient = useCase(CONTACT)
        assertEquals(GenerateInviteQrCodeWithRetryUseCase.Result.Error(errorType = "InviteKeyUnavailableException", attemptsUsed = 1), transient)
        verify(inviteRepository, times(2)).generateInviteLink(CONTACT)
    }

    @Test
    fun `successful but null link returns Error without rendering`() = runTest {
        // InviteRepository types the link as non-null; the cast reaches the defensive null branch.
        @Suppress("UNCHECKED_CAST")
        val nullLink = Result.success<String?>(null) as Result<String>
        whenever(inviteRepository.generateInviteLink(CONTACT)).thenReturn(nullLink)

        val result = useCase(CONTACT, maxRetries = 1)

        assertEquals(
            GenerateInviteQrCodeWithRetryUseCase.Result.Error(errorType = "NullInviteLink", attemptsUsed = 1),
            result,
        )
        verify(qrCodeRenderer, never()).render(any(), any())
    }

    @Test
    fun `no log line carries the contact's name or a failure's text`() = runTest {
        whenever(inviteRepository.generateInviteLink(CONTACT))
            .thenReturn(Result.failure(IllegalStateException("mediator down for did:peer:2.EzOurs")))
            .thenReturn(Result.success(LINK))
        whenever(qrCodeRenderer.render(LINK, QR_SIZE_PX)).thenThrow(IllegalArgumentException("encode failed for $LINK"))

        LogCapture().use { log ->
            useCase(CONTACT, maxRetries = 2)

            val lines = listOf(Log.DEBUG, Log.ERROR).flatMap { log.lines(TAG, it) }.map { it.msg }
            assertTrue("Expected log lines", lines.isNotEmpty())
            assertTrue("Expected no name in $lines", lines.none { CONTACT in it })
            assertTrue("Expected no failure text in $lines", lines.none { "did:" in it || "encode failed" in it || "mediator down" in it })
            assertTrue("Expected the failures' types in $lines", lines.any { it.endsWith("IllegalStateException") } && lines.any { it.endsWith("IllegalArgumentException") })
        }
    }

    private companion object {
        const val TAG = "GenerateInviteQrCodeWithRetryUseCase"
        const val CONTACT = "Alice"
        const val LINK = "https://nyxchat.co/invite#payload"
        const val QR_SIZE_PX = 1600
    }
}
