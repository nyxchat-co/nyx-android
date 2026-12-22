package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.domain.control.ScanIntake
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.repository.ContactVerificationRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the scanner records before its INVITE, and the mark an invite code gets before it leaves the screen. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ScanVerificationUseCasesTest {

    private val verification: ContactVerificationRepository = mock()
    private val inviteRepository: InviteRepository = mock()
    private val prepare = PrepareScanVerificationUseCase(verification)
    private val markExported = MarkInviteExportedUseCase(inviteRepository)

    @Test
    fun `should record every intake`() = runTest {
        for (intake in listOf(ScanIntake.CAMERA, ScanIntake.LINK, ScanIntake.CODE)) {
            prepare("row", intake, "nonce")

            verify(verification).recordScan("row", intake, "nonce")
        }
    }

    @Test
    fun `should let the scan go on when the preparation fails, and pass cancellation on`() = runTest {
        whenever(verification.recordScan(any(), any(), any())).thenThrow(IllegalStateException("db closed"))
        prepare("row", ScanIntake.CAMERA, "nonce")

        whenever(verification.recordScan(any(), any(), any())).thenThrow(CancellationException("gone"))
        val outcome = runCatching { prepare("row", ScanIntake.CAMERA, "nonce") }
        assertTrue(outcome.exceptionOrNull() is CancellationException)
    }

    @Test
    fun `should mark the nonce of the payload and let the code go on a yes`() = runTest {
        whenever(inviteRepository.markExported("n-1")).thenReturn(true)

        assertTrue(markExported("""{"did":"did:peer:2.Ez","nonce":"n-1","name":"Sara"}"""))
        verify(inviteRepository).markExported("n-1")
    }

    @Test
    fun `should refuse a payload with no nonce or that is no JSON, and one whose mark fails`() = runTest {
        assertFalse(markExported("""{"did":"x"}"""))
        assertFalse(markExported("not json"))
        verify(inviteRepository, never()).markExported(any())

        whenever(inviteRepository.markExported("n-2")).thenReturn(false)
        assertFalse(markExported("""{"nonce":"n-2"}"""))

        whenever(inviteRepository.markExported("n-3")).thenThrow(IllegalStateException("store busy"))
        assertFalse(markExported("""{"nonce":"n-3"}"""))
    }
}
