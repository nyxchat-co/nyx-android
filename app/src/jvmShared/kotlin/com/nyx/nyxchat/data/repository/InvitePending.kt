package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl.Companion.FIELD_ACCEPTED_AT
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl.Companion.FIELD_ACCEPTED_SENDER_DID
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl.Companion.FIELD_ACCEPTED_SENDER_NAME
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl.Companion.FIELD_CONTACT_NAME
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl.Companion.FIELD_DECLINED
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl.Companion.FIELD_ENTRIES
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl.Companion.FIELD_EXPIRES_AT
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl.Companion.FIELD_EXPORTED
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl.Companion.FIELD_KIND
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl.Companion.FIELD_MERGE_INTO
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl.Companion.FIELD_MERGE_MENDS
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl.Companion.FIELD_MY_PAIRWISE_DID
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl.Companion.FIELD_MY_SERVER_DID
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl.Companion.FIELD_NONCE
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl.Companion.FIELD_PAIR_SECRET
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl.Companion.FIELD_REQUESTED_BY
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl.Companion.FIELD_REQUEST_NOTE
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl.Companion.FIELD_SLOT_ID
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl.Companion.FIELD_TIMESTAMP
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl.Companion.PENDING_CONNECTIONS_CATEGORY
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl.Companion.PENDING_INDEX_KEY
import com.nyx.nyxchat.data.repository.InviteRepositoryImpl.Companion.TAG
import com.nyx.nyxchat.domain.invite.model.PendingConnection
import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.utils.logging.Logger
import org.json.JSONArray
import org.json.JSONObject

// How InviteRepositoryImpl reads, removes and writes the pending connections and their index in
// the Navia store.

/**
 * The Navia calls an accept makes: the pending-connection records and their index, all in
 * [PENDING_CONNECTIONS_CATEGORY], and the INVITE-ACCEPT's pack. Each answers the way
 * [NaviaRepository] does, a missing record included (a read of it succeeds with null).
 *
 * Two ways in: [onDemandNavia] opens Navia when it is closed, for the accept modal and the
 * other callers that run while the user is signed in; [openNaviaOnly] never opens it, for
 * [resumeUnconfirmedAccepts].
 */
internal interface AcceptNavia {
    /** Whether these calls open Navia when it is closed. */
    val opensNavia: Boolean

    suspend fun read(key: String): com.nyx.nyxchat.domain.model.Result<String?>
    suspend fun insert(key: String, value: String): com.nyx.nyxchat.domain.model.Result<Unit>
    suspend fun update(key: String, value: String): com.nyx.nyxchat.domain.model.Result<Unit>
    suspend fun remove(key: String): com.nyx.nyxchat.domain.model.Result<Unit>
    suspend fun pack(message: String, from: String, to: String): com.nyx.nyxchat.domain.model.Result<RoutedFrame>
}

/**
 * The pending connection stored under [nonce]: null when there is none or it is unusable, and
 * a failure when the store could not be read. A failed read says nothing about the record,
 * which may still hold a live accept.
 */
internal suspend fun InviteRepositoryImpl.readPendingConnection(nonce: String, navia: AcceptNavia): kotlin.Result<PendingConnection?> {
    if (nonce.isBlank() || nonce == PENDING_INDEX_KEY) return kotlin.Result.success(null)

    return when (val result = navia.read(nonce)) {
        is com.nyx.nyxchat.domain.model.Result.Success -> {
            val raw = result.data
            kotlin.Result.success(if (raw.isNullOrBlank()) null else parsePendingConnection(raw, nonce))
        }
        is com.nyx.nyxchat.domain.model.Result.Error -> {
            Logger.w(TAG, "Could not read pending connection: ${result.exception.javaClass.simpleName}")
            kotlin.Result.failure(result.exception)
        }
        is com.nyx.nyxchat.domain.model.Result.Loading ->
            kotlin.Result.failure(IllegalStateException("Unexpected loading state"))
    }
}

/**
 * The index entries whose record may still be live ([PendingConnection.isLive]), by the index
 * timestamp alone. An accept is recorded only while its QR code is unexpired, so a record whose
 * entry is older than both TTLs together cannot hold a live accept either.
 */
internal suspend fun InviteRepositoryImpl.possiblyLiveIndexEntries(now: Long, navia: AcceptNavia): List<Pair<String, Long>> = readPendingIndex(navia).filter { (_, createdAt) ->
    now - createdAt <= AppConstants.Invite.PENDING_CONNECTION_TTL_MS + AppConstants.Invite.UNCONFIRMED_ACCEPT_TTL_MS
}

/** [deletePendingConnection], with the record and the index reached through [navia]. */
internal suspend fun InviteRepositoryImpl.removePendingConnection(nonce: String, navia: AcceptNavia): kotlin.Result<Unit> {
    if (nonce.isBlank()) {
        return kotlin.Result.failure(IllegalArgumentException("Nonce cannot be empty"))
    }

    return when (val result = navia.remove(nonce)) {
        is com.nyx.nyxchat.domain.model.Result.Success -> {
            unindexPendingConnection(nonce, navia)
            Logger.d(TAG, "Pending connection removed")
            kotlin.Result.success(Unit)
        }
        is com.nyx.nyxchat.domain.model.Result.Error -> {
            Logger.w(TAG, "Failed to remove pending connection: ${result.exception.javaClass.simpleName}")
            kotlin.Result.failure(result.exception)
        }
        is com.nyx.nyxchat.domain.model.Result.Loading -> {
            kotlin.Result.failure(IllegalStateException("Unexpected loading state"))
        }
    }
}

internal suspend fun InviteRepositoryImpl.readPendingIndex(navia: AcceptNavia): List<Pair<String, Long>> = try {
    readPendingIndexStrict(navia)
} catch (e: kotlin.coroutines.cancellation.CancellationException) {
    throw e
} catch (e: Exception) {
    Logger.w(TAG, "Pending-connection index is not readable")
    emptyList()
}

/** The index, or an exception when the store could not be read or its JSON is bad: an empty list then would say "no invites". */
internal suspend fun InviteRepositoryImpl.readPendingIndexStrict(navia: AcceptNavia): List<Pair<String, Long>> {
    val raw = when (val result = navia.read(PENDING_INDEX_KEY)) {
        is com.nyx.nyxchat.domain.model.Result.Success -> result.data
        else -> throw IllegalStateException("The pending-connection index could not be read")
    }
    if (raw.isNullOrBlank()) return emptyList()

    val array = JSONObject(raw).optJSONArray(FIELD_ENTRIES) ?: return emptyList()
    return (0 until array.length()).mapNotNull { index ->
        val entry = array.optJSONObject(index) ?: return@mapNotNull null
        val entryNonce = entry.optString(FIELD_NONCE)
        if (entryNonce.isBlank()) null else entryNonce to entry.optLong(FIELD_TIMESTAMP, 0L)
    }
}

/** Rewrites the whole index. The caller holds [InviteRepositoryImpl]'s `indexMutex` (taken after `acceptMutex`). */
internal suspend fun InviteRepositoryImpl.writePendingIndex(entries: List<Pair<String, Long>>, navia: AcceptNavia) {
    val payload = JSONObject().apply {
        put(
            FIELD_ENTRIES,
            JSONArray().apply {
                entries.forEach { (entryNonce, createdAt) ->
                    put(
                        JSONObject().apply {
                            put(FIELD_NONCE, entryNonce)
                            put(FIELD_TIMESTAMP, createdAt)
                        },
                    )
                }
            },
        )
    }.toString()

    // The store separates insert from update, so upsert means trying the update first.
    val updated = navia.update(PENDING_INDEX_KEY, payload)
    if (updated !is com.nyx.nyxchat.domain.model.Result.Success) {
        navia.insert(PENDING_INDEX_KEY, payload)
    }
}

/**
 * Parses a stored pending-connection record. A record missing the DID or the nonce is treated
 * as unusable rather than partially trusted.
 */
private fun InviteRepositoryImpl.parsePendingConnection(raw: String, nonce: String): PendingConnection? = try {
    val json = JSONObject(raw)
    val pairwiseDid = json.optString(FIELD_MY_PAIRWISE_DID)
    if (pairwiseDid.isBlank()) {
        Logger.w(TAG, "Stored pending connection has no pairwise DID")
        null
    } else {
        PendingConnection(
            myPairwiseDid = pairwiseDid,
            myServerDid = json.optString(FIELD_MY_SERVER_DID),
            nonce = json.optString(FIELD_NONCE).ifBlank { nonce },
            contactName = json.optString(FIELD_CONTACT_NAME),
            createdAt = json.optLong(FIELD_TIMESTAMP, 0L),
            acceptedSenderDid = json.optString(FIELD_ACCEPTED_SENDER_DID).ifBlank { null },
            acceptedSenderName = json.optString(FIELD_ACCEPTED_SENDER_NAME).ifBlank { null },
            acceptedAt = if (json.has(FIELD_ACCEPTED_AT)) json.optLong(FIELD_ACCEPTED_AT) else null,
            exported = json.optBoolean(FIELD_EXPORTED, false),
            kind = if (json.optString(FIELD_KIND) == KIND_CODE) PendingConnection.Kind.CODE else PendingConnection.Kind.QR,
            expiresAt = json.optLong(FIELD_EXPIRES_AT, 0L),
            slotId = json.optString(FIELD_SLOT_ID).ifBlank { null },
            requestedBy = json.optString(FIELD_REQUESTED_BY).ifBlank { null },
            requestNote = json.optString(FIELD_REQUEST_NOTE).ifBlank { null },
            declined = json.optBoolean(FIELD_DECLINED, false),
            pairSecret = json.optString(FIELD_PAIR_SECRET).ifBlank { null },
            mergeInto = json.optString(FIELD_MERGE_INTO).ifBlank { null },
            mergeMends = json.optBoolean(FIELD_MERGE_MENDS, false),
        )
    }
} catch (e: Exception) {
    Logger.w(TAG, "Stored pending connection is not readable JSON")
    null
}

/** The stored form of [pending], as [parsePendingConnection] reads it back. */
internal fun InviteRepositoryImpl.serializePendingConnection(pending: PendingConnection): String = JSONObject().apply {
    put(FIELD_MY_PAIRWISE_DID, pending.myPairwiseDid)
    put(FIELD_MY_SERVER_DID, pending.myServerDid)
    put(FIELD_NONCE, pending.nonce)
    put(FIELD_CONTACT_NAME, pending.contactName)
    put(FIELD_TIMESTAMP, pending.createdAt)
    pending.acceptedSenderDid?.let { put(FIELD_ACCEPTED_SENDER_DID, it) }
    pending.acceptedSenderName?.let { put(FIELD_ACCEPTED_SENDER_NAME, it) }
    pending.acceptedAt?.let { put(FIELD_ACCEPTED_AT, it) }
    if (pending.exported) put(FIELD_EXPORTED, true)
    if (pending.isCode) put(FIELD_KIND, KIND_CODE)
    if (pending.expiresAt != 0L) put(FIELD_EXPIRES_AT, pending.expiresAt)
    pending.slotId?.let { put(FIELD_SLOT_ID, it) }
    pending.requestedBy?.let { put(FIELD_REQUESTED_BY, it) }
    pending.requestNote?.let { put(FIELD_REQUEST_NOTE, it) }
    if (pending.declined) put(FIELD_DECLINED, true)
    pending.pairSecret?.let { put(FIELD_PAIR_SECRET, it) }
    pending.mergeInto?.let { put(FIELD_MERGE_INTO, it) }
    if (pending.mergeMends) put(FIELD_MERGE_MENDS, true)
}.toString()

private const val KIND_CODE = "code"
