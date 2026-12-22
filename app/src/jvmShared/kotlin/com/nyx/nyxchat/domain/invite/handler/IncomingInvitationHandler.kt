package com.nyx.nyxchat.domain.invite.handler

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.invite.usecase.ProcessIncomingInvitationUseCase
import com.nyx.nyxchat.domain.invite.usecase.ProcessInviteAcceptUseCase
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Handler for processing incoming invitation messages from WebSocket
 * Handles both INVITE and INVITE-ACCEPT messages
 *
 * A solicited INVITE is stored ([InviteRepository.storePendingInvitation]) and nothing more: once
 * the row is written the handler is done and the frame can be ACKed. The accept modal reads the
 * stored invitations after the PIN until the user accepts or ignores, so an invitation survives
 * the process dying or the app being locked while it waits. Storing is idempotent, and a frame
 * the journal runs again does not notify twice.
 *
 * An INVITE-ACCEPT is idempotent too: the conversation goes ACTIVE once, and a replay finds it
 * ACTIVE and only repairs its contact (`ProcessInviteAcceptUseCase`). An accept that proved the new chat to
 * be a contact's queues a `contact-merge`, which the control outbox sends from the application scope,
 * never from this dispatch stage.
 *
 * A failure the use cases do not turn into a result (a database or Navia error) propagates, so
 * the inbound journal keeps the frame and runs it again.
 *
 * The user is reached only through [InvitationPrompter] and [IncomingNotifier]; the UI layer
 * decides how that looks. An applied INVITE-ACCEPT and a solicited INVITE go to [IncomingNotifier]
 * as a connection (`docs/protocols/push.md`, "What a woken app does", decision C), which shows "New connection" while
 * the app is not in the foreground.
 */
@Singleton
class IncomingInvitationHandler @Inject constructor(
    private val processIncomingInvitationUseCase: ProcessIncomingInvitationUseCase,
    private val processInviteAcceptUseCase: ProcessInviteAcceptUseCase,
    private val inviteRepository: InviteRepository,
    private val invitationPrompter: InvitationPrompter,
    private val incomingNotifier: IncomingNotifier,
    private val flushControlOutbox: FlushControlOutboxUseCase,
    @ApplicationScope private val scope: CoroutineScope,
) {

    companion object {
        private const val TAG = "INVITE_FLOW"
    }

    /**
     * Process incoming WebSocket message and check if it's an invitation or acceptance.
     *
     * An INVITE-ACCEPT is applied inline, before this returns. The inbound pipeline dispatches the
     * next frame only once every handler has returned, and the inviter's first chat messages
     * follow its accept: applied here, the accept has activated its row and removed the peer's
     * leftover PENDING rows before those messages are routed by their `from`. It also keeps two
     * accepts for the same peer from running at once. The accept is local database work only.
     *
     * An INVITE is matched against its pending connection inline too, a parse and one Navia read,
     * so the read runs while the session close still waits for the handlers (`WebSocketManager`,
     * "Navia lifecycle"). Run later, it could meet Navia shut by the close, and the INVITE would be
     * dropped as unsolicited. The row it writes is the only thing the prompt needs.
     */
    suspend fun handleMessage(didCommMessage: String) {
        Logger.i(TAG, "🎯 HANDLER CALLED")
        Logger.d(TAG, "📏 Length: ${didCommMessage.length}")

        // INVITE-ACCEPT is the inviter's side of the handshake
        when (val acceptResult = processInviteAcceptUseCase(didCommMessage)) {
            is ProcessInviteAcceptUseCase.Result.Success -> {
                // Names and conversation ids are relationship metadata; the outcome is enough.
                Logger.i(TAG, "[SENDER] ✅ INVITE-ACCEPT HANDLED - conversation is now ACTIVE")

                // The scanner never sees a modal for the invitation it sent, so this is the
                // only moment it learns the pairing went through. The chats list picks the
                // conversation up by itself once it is ACTIVE, so a confirmation is enough —
                // no navigation, because the user may be in the middle of something else.
                invitationPrompter.announceConnectionActive()
                incomingNotifier.notifyIncoming(NotificationKind.CONNECTION)
                scope.launch { flushControlOutbox() }
                return
            }
            is ProcessInviteAcceptUseCase.Result.Error -> {
                Logger.e(TAG, "[SENDER] ❌ INVITE-ACCEPT ERROR: ${acceptResult.message}")
                return
            }
            is ProcessInviteAcceptUseCase.Result.NotInviteAccept -> {
                // Not an INVITE-ACCEPT, try processing as INVITE
            }
        }

        // If not INVITE-ACCEPT, try processing as INVITE (for Sara's side)
        when (val inviteResult = processIncomingInvitationUseCase(didCommMessage)) {
            is ProcessIncomingInvitationUseCase.Result.Success -> {
                Logger.i(TAG, "[RECEIVER] ✅ INVITE PARSED")
                // Stored before anything else: the row is the prompt. A redelivery finds it there.
                if (inviteRepository.storePendingInvitation(inviteResult.invitation)) {
                    Logger.i(TAG, "[RECEIVER] 📱 INVITATION STORED FOR THE ACCEPT MODAL")
                    incomingNotifier.notifyIncoming(NotificationKind.CONNECTION)
                } else {
                    Logger.d(TAG, "[RECEIVER] Invitation already waiting for an answer")
                }
            }
            is ProcessIncomingInvitationUseCase.Result.Rejected -> {
                // A well-formed INVITE we never solicited. Drop it without a modal and
                // without a reply — answering would confirm the DID is live.
                Logger.w(TAG, "[RECEIVER] 🚫 UNSOLICITED INVITE IGNORED (${inviteResult.reason})")
            }
            is ProcessIncomingInvitationUseCase.Result.Error -> {
                // Not an invitation message or parsing error - ignore silently
                // (Most WebSocket messages won't be invitations or acceptances)
                Logger.v(TAG, "❌ ${inviteResult.message}")
            }
        }
    }
}
