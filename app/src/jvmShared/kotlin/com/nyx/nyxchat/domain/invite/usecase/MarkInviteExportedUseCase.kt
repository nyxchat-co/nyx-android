package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject

/**
 * Records that an invite code is about to leave the screen it is shown on, before it does: the
 * link shared or copied, or its image shared. Each way out of the screen goes through this first,
 * and goes on only when it says yes, because a code that is marked here is never taken for one
 * that only a device in front of the screen could hold.
 */
class MarkInviteExportedUseCase @Inject constructor(
    private val inviteRepository: InviteRepository,
) {

    /**
     * @param qrData the code's payload, the string its QR image holds
     * @return whether the code may leave: false when its record could not be written, or the
     *   payload names no nonce
     */
    suspend operator fun invoke(qrData: String): Boolean {
        val nonce = try {
            JSONObject(qrData).optString("nonce", "")
        } catch (e: JSONException) {
            ""
        }
        if (nonce.isBlank()) return false
        return try {
            inviteRepository.markExported(nonce)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "The invite could not be marked as exported: ${e.javaClass.simpleName}")
            false
        }
    }

    private companion object {
        const val TAG = "INVITE_FLOW"
    }
}
