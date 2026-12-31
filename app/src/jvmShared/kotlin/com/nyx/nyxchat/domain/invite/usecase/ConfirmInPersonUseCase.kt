package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.repository.ContactVerificationRepository
import com.nyx.nyxchat.domain.repository.FlushCause
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The scanner's "verified in person" on the chat a camera scan recognised: the chat is marked verified
 * and the contact is told, with a `contact-confirm` in that chat, that its code was read in person. Only a
 * person's tap runs it; recognising a code never does.
 */
class ConfirmInPersonUseCase @Inject constructor(
    private val verification: ContactVerificationRepository,
    private val flushControlOutbox: FlushControlOutboxUseCase,
    @ApplicationScope private val scope: CoroutineScope,
) {

    /** @return whether the chat was marked and the frame queued */
    suspend operator fun invoke(conversationId: String, codeDid: String, nonce: String): Boolean {
        val queued = verification.confirmInPerson(conversationId, codeDid, nonce)
        if (queued) scope.launch { flushControlOutbox(FlushCause.Chat(conversationId)) }
        return queued
    }
}
