package com.nyx.nyxchat.ui.invite

import android.content.Intent
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.control.VerifyLinkCodec
import com.nyx.nyxchat.domain.invite.InviteLinkCodec
import com.nyx.nyxchat.domain.invite.PendingInviteStore
import com.nyx.nyxchat.domain.invite.PendingVerifyLinkStore
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** What [InviteLinkIntake.accept] made of a link. */
sealed interface InviteLinkOutcome {
    /** Not an invite link, or not a whole one: say "invalid". */
    data object Refused : InviteLinkOutcome

    /** Parked in a store, to be confirmed in a modal over any screen (an invite) or in a sheet (a verification link). */
    data object Accepted : InviteLinkOutcome
}

/**
 * The logic of `InviteLinkActivity`, apart from the activity so it can be tested: decodes the
 * link and parks what it carried: an invite for the app-level confirmation, or a verification link
 * (`https://<INVITE_HOST>/v#<payload>`) for its sheet.
 *
 * It checks nothing about setup. The entry point is exported and runs before anything else of the
 * app has, and the main screen, which exists only past setup and the PIN, shows the confirmation.
 * Nothing about the link is logged.
 */
class InviteLinkIntake @Inject constructor(
    private val store: PendingInviteStore,
    private val verifyLinks: PendingVerifyLinkStore,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    suspend fun accept(received: Intent?): InviteLinkOutcome = withContext(ioDispatcher) {
        val link = received?.takeIf { it.action == Intent.ACTION_VIEW }?.dataString
            ?: run {
                Logger.d(TAG, "Invite link refused: no VIEW data")
                return@withContext InviteLinkOutcome.Refused
            }
        val code = try {
            InviteLinkCodec.decode(link)
        } catch (e: RuntimeException) {
            null
        }
        if (code != null) {
            store.offer(code)
            Logger.d(TAG, "Invite link accepted: kind=invite, stored")
            return@withContext InviteLinkOutcome.Accepted
        }
        val verifies = try {
            VerifyLinkCodec.decode(link) != null
        } catch (e: RuntimeException) {
            false
        }
        if (!verifies) {
            Logger.d(TAG, "Invite link refused: not an invite, not a verification link")
            return@withContext InviteLinkOutcome.Refused
        }
        // Parked as it came: the sheet reads it again, and shows it only past the PIN
        verifyLinks.offer(link)
        Logger.d(TAG, "Invite link accepted: kind=verify, stored")
        InviteLinkOutcome.Accepted
    }

    private companion object {
        const val TAG = "INVITE_LINK"
    }
}
