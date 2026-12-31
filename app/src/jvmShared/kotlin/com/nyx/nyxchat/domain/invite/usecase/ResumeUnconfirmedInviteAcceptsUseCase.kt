package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.control.usecase.ApplyDefaultChatTimerUseCase
import com.nyx.nyxchat.domain.control.usecase.OwePeerProfileUseCase
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The outbox for 1:1 invite accepts: finishes every accept whose INVITE-ACCEPT may have gone out
 * without the mediator confirming it ([InviteRepository.resumeUnconfirmedAccepts]).
 *
 * An unconfirmed accept is usually one the scanner already applied: the mediator relayed the
 * INVITE-ACCEPT and only its confirmation was lost, with the socket or behind a decode backlog.
 * The scanner then shows the chat as live, and only this device knows the accept is unfinished.
 * The accept modal is not enough to finish it: the user can dismiss it after the error, and it is
 * gone with the process. [resumeUntilCancelled] runs for each authenticated connection, so the
 * accept completes whichever way the modal went. Repeating an accept is safe: the scanner applies
 * one once.
 *
 * Never throws, except to propagate cancellation; a failed accept stays recorded for the next
 * attempt until it runs out of time ([AppConstants.Invite.UNCONFIRMED_ACCEPT_TTL_MS]). A pass never
 * opens the secure store the app lock closes: one that finds it closed stops and leaves the
 * accepts it had not finished as they were for the next connection.
 */
class ResumeUnconfirmedInviteAcceptsUseCase @Inject constructor(
    private val inviteRepository: InviteRepository,
    private val applyDefaultChatTimer: ApplyDefaultChatTimerUseCase,
    private val owePeerProfile: OwePeerProfileUseCase,
    @ApplicationScope private val scope: CoroutineScope,
) {

    /** One pass over every recorded accept. */
    suspend operator fun invoke() = pass { inviteRepository.resumeUnconfirmedAccepts(::committed) }

    /** One pass over the accepts sent from [mailboxDid], whose link has just come up. */
    suspend fun fromMailbox(mailboxDid: String) = pass { inviteRepository.resumeUnconfirmedAcceptsFrom(mailboxDid, ::committed) }

    private fun committed(conversationId: String) {
        scope.launch {
            owePeerProfile(conversationId, handshake = true)
            applyDefaultChatTimer(conversationId, byPerson = false)
        }
    }

    private suspend fun pass(resume: suspend () -> Unit) {
        try {
            resume()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.w(TAG, "Could not resume unconfirmed invite accepts: ${e.javaClass.simpleName}")
        }
    }

    /**
     * A pass now, then another [AppConstants.Invite.UNCONFIRMED_ACCEPT_RETRY_DELAY_MS] after each
     * accept that ends unfinished with its INVITE-ACCEPT possibly out
     * ([InviteRepository.unconfirmedAccepts]), until the caller cancels it. Meant to run for the
     * life of one authenticated connection: a socket that stays up can go hours without a
     * reconnect, and an accept whose confirmation was lost on it, or that was confirmed but not
     * committed (from the modal or from a pass here), would otherwise wait all that time while its
     * scanner is live.
     *
     * The cues are collected from before the first pass, so an accept that pass leaves unfinished
     * is retried too. Retries stop once a pass leaves nothing unfinished. Cues that arrive during
     * a pass are merged, so they cost one more pass, not one each.
     */
    suspend fun resumeUntilCancelled() {
        coroutineScope {
            launch(start = CoroutineStart.UNDISPATCHED) {
                inviteRepository.unconfirmedAccepts.collect {
                    delay(AppConstants.Invite.UNCONFIRMED_ACCEPT_RETRY_DELAY_MS)
                    invoke()
                }
            }
            invoke()
        }
    }

    private companion object {
        const val TAG = "INVITE_FLOW_SENDER"
    }
}
