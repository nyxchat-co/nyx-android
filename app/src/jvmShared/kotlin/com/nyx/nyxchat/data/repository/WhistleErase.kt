package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_BODY
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_FROM
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_ID
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_TO
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_TYPE
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.TAG
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

// How WhistleRepositoryImpl asks the organisation to erase a thread the source deletes.

/**
 * Asks the organisation to erase the thread of [conversationId] (`navia-whistle/1.0/erase`), and
 * succeeds only when the mediator took the request. The caller deletes nothing before that.
 *
 * The frame goes from the whistle's DID to the organisation's opener DID, bare like the `open`
 * (no session covers the opener DID): the gateway holds the opener key, so it proves the sender
 * and acts by itself, where a frame for a thread DID waits for an operator's browser. The opener
 * DID is the pending record's for a PENDING whistle, and the directory's for the thread's
 * organisation otherwise. Where there is none, or the link does not come up, or the mediator does
 * not answer, the result is an error and nothing was queued: a pending erase would be a record on
 * this phone that names the organisation, so the source is asked again instead.
 *
 * A success means the mediator took the request, not that the organisation erased anything.
 */
internal suspend fun WhistleRepositoryImpl.eraseThreadAtOrganisation(conversationId: String): Result<Unit> = try {
    val conversation = conversationDao.getConversationById(conversationId)?.let(ConversationMapper::toDomainModel)
    val whistleDid = conversation?.participants?.firstOrNull { it.isCurrentUser }?.userId
    when {
        conversation == null || conversation.type != ConversationType.WHISTLE ->
            Result.Error(AppError.ValidationError("Conversation is not a whistle"))

        whistleDid == null || conversation.status == ConversationStatus.CLOSED ->
            Result.Error(AppError.ValidationError("Whistle cannot be erased at the organisation"))

        else -> {
            val openerDid = if (conversation.status == ConversationStatus.PENDING) {
                pendingStore.nonceOfConversation(conversationId)?.let { pendingStore.read(it) }?.openerDid
            } else {
                conversation.orgId?.let { directoryDidOf(it) }
            }
            if (openerDid == null) {
                Logger.w(TAG, "Whistle erase not sent: no opener DID known")
                Result.Error(AppError.NetworkError("Could not reach the organisation"))
            } else {
                sendErase(whistleDid, openerDid)
            }
        }
    }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Logger.e(TAG, "Could not ask the organisation to erase a whistle: ${e.javaClass.simpleName}")
    Result.Error(AppError.NetworkError("Could not reach the organisation"))
}

private suspend fun WhistleRepositoryImpl.sendErase(whistleDid: String, openerDid: String): Result<Unit> {
    if (!awaitLink(whistleDid, AppConstants.Whistle.CLOSE_WAIT_FOR_LINK_MS)) {
        Logger.w(TAG, "Whistle erase not sent: the link did not authenticate in time")
        return Result.Error(AppError.NetworkError("Could not reach the organisation"))
    }
    val envelope = eraseEnvelope(UUID.randomUUID().toString(), whistleDid, openerDid)
    return try {
        when (whistleWire.send(whistleDid, openerDid, envelope, openNavia = true)) {
            is AckResult.Acked -> Result.Success(Unit)
            else -> {
                Logger.w(TAG, "The whistle erase was not confirmed")
                Result.Error(AppError.NetworkError("Could not reach the organisation"))
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: NaviaClosedException) {
        Result.Error(AppError.NetworkError("Could not reach the organisation"))
    }
}

/**
 * The plaintext of the erase, byte for byte what the gateway's fixture
 * (`docs/fixtures/whistle-erase.json`) holds: `id`, `type`, `from`, `to` (the opener DID alone)
 * and the body `{}`, in that order, without whitespace.
 */
internal fun eraseEnvelope(id: String, whistleDid: String, openerDid: String): String = JSONObject().apply {
    put(FIELD_ID, id)
    put(FIELD_TYPE, DidCommTypes.WHISTLE_ERASE)
    put(FIELD_FROM, whistleDid)
    put(FIELD_TO, JSONArray().put(openerDid))
    put(FIELD_BODY, JSONObject())
}.toString()
