package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.domain.control.usecase.ApplyDefaultChatTimerUseCase
import com.nyx.nyxchat.domain.control.usecase.OwePeerProfileUseCase
import com.nyx.nyxchat.domain.invite.model.AcceptInvitationRequest
import com.nyx.nyxchat.domain.invite.model.AcceptInvitationResult
import com.nyx.nyxchat.domain.invite.model.InvitationRejectionReason
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

/**
 * Use case for accepting a connection invitation.
 *
 * Failures are typed rather than carried as message strings: the app ships eleven locales, so the
 * wording of a refusal belongs to the UI layer and only the reason crosses this boundary.
 */
class AcceptInvitationUseCase @Inject constructor(
    private val inviteRepository: InviteRepository,
    private val applyDefaultChatTimer: ApplyDefaultChatTimerUseCase,
    private val owePeerProfile: OwePeerProfileUseCase,
) {
    sealed class Result {
        data class Success(val conversationId: String) : Result()

        /** The invitation failed validation — see [InvitationRejectionReason]. */
        data class Rejected(val reason: InvitationRejectionReason) : Result()

        /** The accept needs the connection to the mediator, and there is none. Nothing was sent. */
        data object NeedsConnection : Result()

        /** Something else went wrong. [message] is for logs, never for display. */
        data class Error(val message: String?) : Result()
    }

    /**
     * Accept a connection invitation.
     *
     * On success the conversation is active.
     *
     * @param request The invitation acceptance request
     * @return [Result.Success] with the new conversation id, or a typed failure
     */
    suspend operator fun invoke(request: AcceptInvitationRequest): Result {
        if (request.inviteId.isBlank()) {
            return Result.Error("Invite ID cannot be empty")
        }

        if (request.senderDid.isBlank()) {
            return Result.Error("Sender DID cannot be empty")
        }

        return try {
            when (val result = inviteRepository.acceptInvitation(request)) {
                is AcceptInvitationResult.Success -> {
                    owePeerProfile(result.conversationId, handshake = true)
                    if (!result.alreadyAccepted) applyDefaultChatTimer(result.conversationId)
                    Result.Success(result.conversationId)
                }
                is AcceptInvitationResult.Rejected -> Result.Rejected(result.reason)
                is AcceptInvitationResult.NeedsConnection -> Result.NeedsConnection
                is AcceptInvitationResult.Failed -> Result.Error(result.message)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.Error(e.message)
        }
    }
}
