package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.domain.invite.InviteCodeLimitException
import com.nyx.nyxchat.domain.invite.model.InviteCode
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.utils.logging.Logger
import javax.inject.Inject

/** What making a one-time code came to. */
sealed interface CodeMade {
    data class Made(val code: InviteCode) : CodeMade

    /** The account holds as many live codes as the mediator allows and none can be revoked: a new one waits for the oldest to lapse. */
    data object LimitReached : CodeMade

    data object Failed : CodeMade
}

/** Makes the one-time word code shown beside the QR code, as an invite of its own (`docs/protocols/word-codes.md`). */
class CreateInviteCodeUseCase @Inject constructor(
    private val inviteRepository: InviteRepository,
) {
    suspend operator fun invoke(): CodeMade = inviteRepository.createInviteCode().fold(
        onSuccess = { CodeMade.Made(it) },
        onFailure = {
            // The type only: the text can quote DIDs
            Logger.w(TAG, "One-time code not made: ${it.javaClass.simpleName}")
            if (it is InviteCodeLimitException) CodeMade.LimitReached else CodeMade.Failed
        },
    )

    private companion object {
        const val TAG = "CreateInviteCode"
    }
}
