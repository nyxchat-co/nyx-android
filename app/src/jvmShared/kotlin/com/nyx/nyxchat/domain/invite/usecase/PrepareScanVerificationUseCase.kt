package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.domain.repository.ContactVerificationRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

/**
 * What the scanner does for contact verification before its INVITE goes out: keeps how the code was
 * read and the code's nonce on the PENDING row. A code that came as a link or an image may have been
 * seen by anyone, so only a camera scan can verify a chat. Verification is a bonus on the pairing,
 * never a condition of it: a failure here leaves the scan unverifiable and the INVITE goes out as it
 * would have.
 */
class PrepareScanVerificationUseCase @Inject constructor(
    private val verification: ContactVerificationRepository,
) {

    /**
     * @param conversationId the scan's PENDING row
     * @param intake how the code was read ([com.nyx.nyxchat.domain.control.ScanIntake])
     * @param nonce the code's nonce
     */
    suspend operator fun invoke(conversationId: String, intake: String, nonce: String) {
        try {
            verification.recordScan(conversationId, intake, nonce)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable handed to Logger reaches logcat unsanitised in debug builds
            Logger.w(TAG, "The scan could not be prepared for verification: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "INVITE_FLOW"
    }
}
