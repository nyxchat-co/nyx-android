package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

/**
 * Use case for sending AUTH messages to scanned contacts
 */
class SendAuthMessageUseCase @Inject constructor(
    private val inviteRepository: InviteRepository,
) {

    /**
     * Sends AUTH message to establish connection with scanned contact
     *
     * @param myDid My DID generated for this contact
     * @param contactDid The contact's DID from scanned QR
     * @return Result<String> Success with response or failure with error
     */
    suspend operator fun invoke(myDid: String, contactDid: String): kotlin.Result<String> {
        // Validate input
        if (myDid.isBlank()) {
            return kotlin.Result.failure(IllegalArgumentException("My DID cannot be empty"))
        }

        if (contactDid.isBlank()) {
            return kotlin.Result.failure(IllegalArgumentException("Contact DID cannot be empty"))
        }

        return try {
            inviteRepository.sendAuthMessage(myDid, contactDid)
        } catch (e: CancellationException) {
            // Cancellation propagates so the caller's scope stops with it.
            throw e
        } catch (e: Exception) {
            kotlin.Result.failure(e)
        }
    }

    /**
     * AUTH for [myDid] before there is a contact to name: a word code's requester registers its DID first, and learns
     * whose code it takes only from the slot.
     */
    suspend fun advertise(myDid: String): kotlin.Result<String> = invoke(myDid, contactDid = ADVERTISE_ONLY)

    private companion object {
        /** The AUTH of a receive DID does not use the contact's DID; this fills the parameter. */
        const val ADVERTISE_ONLY = "-"
    }
}
