package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.domain.control.ScanIntake
import com.nyx.nyxchat.domain.conversation.usecase.CreateConversationUseCase
import com.nyx.nyxchat.domain.conversation.usecase.DeleteConversationUseCase
import com.nyx.nyxchat.domain.invite.model.pendingDirectConversation
import com.nyx.nyxchat.domain.model.InviteKeys
import com.nyx.nyxchat.domain.model.JsonText
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.qr.usecase.ValidateConnectionCodeUseCase
import com.nyx.nyxchat.domain.websocket.model.SendUnconfirmedException
import com.nyx.nyxchat.domain.whistle.ReceiveDidFactory
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

/**
 * Takes a contact's QR code that a linked device scanned and sends the invite, with no screen: the check of the code, a
 * look for a chat with its owner, a fresh receive DID, AUTH, a PENDING conversation named as the code names the contact,
 * and the INVITE. The main device runs it for a linked device (protocol 7.7, `take-code` with the text of the code); nobody is asked to name the contact.
 */
class RequestWithQrUseCase @Inject constructor(
    private val validate: ValidateConnectionCodeUseCase,
    private val endpoint: GetMediatorServiceEndpointUseCase,
    private val generateDid: GeneratePairwiseDidUseCase,
    private val sendAuth: SendAuthMessageUseCase,
    private val recognise: RecogniseCodeUseCase,
    private val prepareVerification: PrepareScanVerificationUseCase,
    private val createConversation: CreateConversationUseCase,
    private val deleteConversation: DeleteConversationUseCase,
    private val sendInvite: SendInviteMessageUseCase,
    private val receiveDids: ReceiveDidFactory,
) {

    sealed interface Outcome {
        /** The INVITE is on its way; [conversation] is the PENDING chat. */
        class Sent(val conversation: String) : Outcome

        /** The text is not a contact's code. */
        data object Invalid : Outcome

        /** A chat with the code's owner exists already; nothing was sent. */
        data object Known : Outcome

        data object Failed : Outcome
    }

    suspend operator fun invoke(qr: String, ownName: String): Outcome {
        val valid = (validate(qr) as? ValidateConnectionCodeUseCase.Result.Success)?.isValid == true
        val code = if (valid) parse(qr) else null
        if (code == null) return Outcome.Invalid
        val serviceEndpoint = endpoint() ?: return Outcome.Failed
        val myDid = (generateDid(serviceEndpoint, listOf(BuildConfig.FIXED_MEDIATOR_DID)) as? Result.Success)?.data ?: return Outcome.Failed
        if (recognise(code.did, code.nonce, via = myDid) != null) return discarded(myDid, Outcome.Known)
        if (sendAuth(myDid, code.did).isFailure) return discarded(myDid, Outcome.Failed)
        val pending = pendingDirectConversation(code.did, myDid, ownName, code.name)
        if (createConversation(pending).isFailure) return discarded(myDid, Outcome.Failed)
        prepareVerification(pending.id, ScanIntake.LINK, code.nonce)
        val sent = sendInvite(myDid, code.did, code.nonce, ownName, code.keys)
        if (sent.isFailure && sent.exceptionOrNull() !is SendUnconfirmedException) {
            deleteConversation(pending.id)
            return discarded(myDid, Outcome.Failed)
        }
        return Outcome.Sent(pending.id)
    }

    private suspend fun discarded(did: String, outcome: Outcome): Outcome {
        receiveDids.discard(did)
        return outcome
    }

    private class Code(val did: String, val nonce: String, val name: String, val keys: InviteKeys)

    private fun parse(qr: String): Code? = try {
        val json = requireNotNull(JsonText.objectOf(qr))
        Code(json.getString("did"), json.getString("nonce"), json.getString("name"), requireNotNull(InviteKeys.decode(json.getJSONObject("rk"))))
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        null
    }
}
