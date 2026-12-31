package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.model.InviteKeys
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.domain.websocket.model.SendUnconfirmedException
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

/**
 * Use case for sending INVITE messages to scanned contacts
 */
class SendInviteMessageUseCase @Inject constructor(
    private val inviteRepository: InviteRepository,
    private val sync: dagger.Lazy<SentSync> = dagger.Lazy { SentSync.None },
) {

    /**
     * Sends INVITE message to scanned contact with nonce and name
     *
     * @param myDid My DID generated for this contact
     * @param contactDid The contact's DID from scanned QR
     * @param nonce The nonce from scanned QR
     * @param contactName My name to send to the contact
     * @param keys The `rk` of the scanned QR: the contact's keys but for the ML-KEM key, which is fetched and checked against `kh`
     * @param kem The ML-KEM key a one-time word code carried; null for a QR code, whose key is fetched
     * @param note The optional note of a word-code request
     * @return Result<String> Success with response or failure with error
     */
    suspend operator fun invoke(
        myDid: String,
        contactDid: String,
        nonce: String,
        contactName: String,
        keys: InviteKeys,
        kem: ByteArray? = null,
        note: String? = null,
    ): kotlin.Result<String> {
        // Validate input
        if (myDid.isBlank()) {
            return kotlin.Result.failure(IllegalArgumentException("My DID cannot be empty"))
        }

        if (contactDid.isBlank()) {
            return kotlin.Result.failure(IllegalArgumentException("Contact DID cannot be empty"))
        }

        if (nonce.isBlank()) {
            return kotlin.Result.failure(IllegalArgumentException("Nonce cannot be empty"))
        }

        if (contactName.isBlank()) {
            return kotlin.Result.failure(IllegalArgumentException("Contact name cannot be empty"))
        }

        if (contactName.length > 50) {
            return kotlin.Result.failure(IllegalArgumentException("Contact name too long"))
        }

        return try {
            inviteRepository.sendInviteMessage(myDid, contactDid, nonce, contactName, keys, kem, note).also {
                // The chat stands now and waits for the answer; one whose invite did not go is deleted by the caller
                if (it.isSuccess || it.exceptionOrNull() is SendUnconfirmedException) sync.get().chatMade()
            }
        } catch (e: CancellationException) {
            // The caller's scope is gone; reporting a failure would let it carry on as if it were not.
            throw e
        } catch (e: Exception) {
            kotlin.Result.failure(e)
        }
    }
}
