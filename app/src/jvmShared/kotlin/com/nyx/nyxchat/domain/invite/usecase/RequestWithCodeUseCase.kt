package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.domain.conversation.usecase.CreateConversationUseCase
import com.nyx.nyxchat.domain.conversation.usecase.DeleteConversationUseCase
import com.nyx.nyxchat.domain.invite.WordCode
import com.nyx.nyxchat.domain.invite.WordCodeParse
import com.nyx.nyxchat.domain.invite.model.CodeTake
import com.nyx.nyxchat.domain.invite.model.pendingDirectConversation
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.websocket.model.SendUnconfirmedException
import java.security.SecureRandom
import javax.inject.Inject

/**
 * Takes a contact's one-time word code and sends the invite, with no screen: a fresh receive DID, the take, a PENDING
 * conversation and the INVITE. The main device runs it for a linked device that entered the code. One attempt: a code
 * that did not go through is not resumed, the person enters it again.
 */
class RequestWithCodeUseCase @Inject constructor(
    private val wordCode: WordCode,
    private val endpoint: GetMediatorServiceEndpointUseCase,
    private val generateDid: GeneratePairwiseDidUseCase,
    private val sendAuth: SendAuthMessageUseCase,
    private val take: TakeInviteCodeUseCase,
    private val createConversation: CreateConversationUseCase,
    private val deleteConversation: DeleteConversationUseCase,
    private val sendInvite: SendInviteMessageUseCase,
) {

    /** The id of the PENDING conversation, or null when the code is no code, was refused or the invite did not leave. */
    suspend operator fun invoke(text: String, ownName: String): String? {
        val code = (wordCode.parse(text) as? WordCodeParse.Valid)?.code ?: return null
        try {
            val serviceEndpoint = endpoint() ?: return null
            val myDid = (generateDid(serviceEndpoint, listOf(BuildConfig.FIXED_MEDIATOR_DID)) as? Result.Success)?.data ?: return null
            if (sendAuth.advertise(myDid).isFailure) return withdrawn(myDid)
            val taken = take(code, myDid, ByteArray(CLAIM_BYTES).also(SecureRandom()::nextBytes)) as? CodeTake.Taken ?: return withdrawn(myDid)
            val pending = pendingDirectConversation(taken.did, myDid, ownName, contactName = "")
            if (createConversation(pending).isFailure) return withdrawn(myDid)
            val sent = sendInvite(myDid, taken.did, taken.nonce, ownName, taken.keys, kem = taken.kem)
            if (sent.isFailure && sent.exceptionOrNull() !is SendUnconfirmedException) {
                deleteConversation(pending.id)
                return withdrawn(myDid)
            }
            return pending.id
        } finally {
            code.fill(0)
        }
    }

    private suspend fun withdrawn(did: String): String? {
        take.withdraw(did)
        return null
    }

    private companion object {
        const val CLAIM_BYTES = 16
    }
}
