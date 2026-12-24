package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.domain.control.KnownChat
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.repository.ContactVerificationRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

/**
 * The scanner's question to the code it just read: is it a contact's I already have a chat with?
 * (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet", "Contact verification").
 *
 * The code's owner publishes the sealed set of its recognition tags beside the code's ML-KEM key. This
 * device reads the set, as it reads the key, and looks for a tag of a chat of its own. Nothing is sent to
 * the code's DID, so the owner never learns of a scan that matches. The set is read for every scan,
 * whatever chats this device has, except for a code this device made itself. A set that cannot be read, or holds no tag of ours, ends with null, and
 * the invite modal follows as it would have: recognising never blocks the invite.
 */
class RecogniseCodeUseCase @Inject constructor(
    private val verification: ContactVerificationRepository,
    private val inviteRepository: InviteRepository,
) {

    /**
     * @param codeDid the DID of the scanned code
     * @param nonce the code's nonce
     * @param via the scanner's fresh DID for this scan, which asks for the set
     * @return the chat of this device that is the code's owner, or null
     */
    suspend operator fun invoke(codeDid: String, nonce: String, via: String): KnownChat? {
        // Our own code carries the tags of our own chats: reading it back would name one of them
        if (codeDid in inviteRepository.pendingInviteDids()) return null
        val known = inviteRepository.fetchKnownTags(codeDid, nonce, via) ?: return null
        return try {
            verification.recognise(known, codeDid, nonce, excluding = null, includingBlocked = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "The chats could not be matched against a code: ${e.javaClass.simpleName}")
            null
        }
    }

    private companion object {
        const val TAG = "INVITE_FLOW"
    }
}
