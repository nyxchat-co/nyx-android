package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_NONCE
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.FIELD_ORG_ID
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.Companion.TAG
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.utils.logging.Logger
import com.nyx.nyxchat.utils.optStringOrNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * The records of whistles still waiting for their accept, in the Navia secure store under the
 * whistle category, keyed by nonce, with the index of issued nonces that the store's lack of a
 * "list a category" call makes necessary.
 */
internal class PendingWhistleStore(private val naviaRepository: NaviaRepository) {

    /**
     * Serialises every read-modify-write of the pending-whistle index.
     *
     * The index is a single JSON record in the Navia store, so adding a nonce means reading the
     * list, appending, and writing it back. Four call sites reach it concurrently - opening a
     * whistle, an incoming accept, an incoming close, and the link-up pass that runs when a whistle's
     * link authenticates, which is the same moment the mediator flushes whatever it queued while the
     * app was away. Two of those interleaving loses a nonce, and a lost nonce is an
     * accept that can never be matched: the whistle stays PENDING forever with nothing to retry.
     */
    private val pendingIndexMutex = Mutex()

    /**
     * Serialises the read-modify-write of one pending record and its removal, so an open's
     * confirmation that lands after the accept removed the record cannot write it back.
     * Taken before [pendingIndexMutex], never inside it.
     */
    private val pendingRecordMutex = Mutex()

    /** The nonce of the pending record of [whistleDid], if it has one. */
    suspend fun nonceOfWhistleDid(whistleDid: String): String? {
        val nonces = pendingIndexMutex.withLock { readIndex().map { it.first } }
        return nonces.firstOrNull { read(it)?.whistleDid == whistleDid }
    }

    suspend fun nonceOfConversation(conversationId: String): String? {
        val nonces = pendingIndexMutex.withLock { readIndex().map { it.first } }
        return nonces.firstOrNull { read(it)?.conversationId == conversationId }
    }

    /** The whistle DID of every pending record still in the store. */
    suspend fun whistleDids(): List<String> {
        // Snapshot under the lock so this cannot read an index that is halfway through a rewrite.
        val nonces = pendingIndexMutex.withLock { readIndex().map { it.first } }
        return nonces.mapNotNull { nonce -> read(nonce)?.whistleDid }
    }

    // pending records

    /**
     * Records `{whistle DID, organisation, opener DID, nonce, conversation}` under the whistle
     * category in the Navia secure store, keyed by nonce.
     *
     * Mirrors the pending-connection handling in the invite flow, including its index: the store
     * has no "list a category" call, so the repository keeps its own list of issued nonces and
     * sweeps the expired ones. Each record holds a pairwise DID, so leaving them to accumulate for
     * the life of the install is exactly what this feature cannot afford.
     */
    suspend fun store(nonce: String, pending: PendingWhistle): Boolean {
        sweepExpired()

        val stored = naviaRepository.storeSecureData(PENDING_WHISTLES_CATEGORY, nonce, pending.toJson())
        if (stored !is Result.Success) {
            Logger.e(TAG, "Could not store the pending whistle")
            return false
        }
        index(nonce, pending.createdAt)
        return true
    }

    private fun PendingWhistle.toJson(): String = JSONObject().apply {
        put(FIELD_WHISTLE_DID, whistleDid)
        put(FIELD_ORG_ID, orgId)
        put(FIELD_OPENER_DID, openerDid)
        conversationId?.let { put(FIELD_CONVERSATION_ID, it) }
        put(FIELD_CREATED_AT, createdAt)
        openId?.let { put(FIELD_OPEN_ID, it) }
        put(FIELD_OPEN_CONFIRMED, openConfirmed)
        put(FIELD_OPEN_ATTEMPTS, openAttempts)
        put(FIELD_OPEN_LAST_ATTEMPT_AT, openLastAttemptAt)
        put(FIELD_OPEN_GIVEN_UP, openGivenUp)
        put(FIELD_BUSY_UNTIL_AT, busyUntilAt)
        put(FIELD_BUSY_RESENDS, busyResends)
    }.toString()

    /**
     * Changes the record under [nonce] with [change], when it is still there. The accept removes a
     * record for good, so a change that comes after it finds nothing and writes nothing.
     */
    suspend fun change(nonce: String, change: (PendingWhistle) -> PendingWhistle): PendingWhistle? = pendingRecordMutex.withLock {
        val current = read(nonce) ?: return@withLock null
        val next = change(current)
        val updated = naviaRepository.updateSecureData(PENDING_WHISTLES_CATEGORY, nonce, next.toJson())
        if (updated !is Result.Success) {
            Logger.e(TAG, "Could not update the pending whistle")
            return@withLock null
        }
        next
    }

    suspend fun markOpenConfirmed(nonce: String) {
        change(nonce) { it.copy(openConfirmed = true) }
    }

    /**
     * The pending record stored under [nonce], or null when there is none or it is unusable. A
     * store that could not be read is null as well, unless [failOnUnreadable]: then it is thrown,
     * for the inbound accept, which must not take a failed read for an unknown nonce and settle
     * the frame unjudged.
     */
    suspend fun read(nonce: String, failOnUnreadable: Boolean = false): PendingWhistle? {
        if (nonce.isBlank() || nonce == PENDING_INDEX_KEY) return null

        val raw = when (val result = naviaRepository.getSecureData(PENDING_WHISTLES_CATEGORY, nonce)) {
            is Result.Success -> result.data
            is Result.Error -> if (failOnUnreadable) throw result.exception else null
            is Result.Loading -> if (failOnUnreadable) throw IllegalStateException("Unexpected loading state") else null
        }
        if (raw.isNullOrBlank()) return null

        return try {
            val json = JSONObject(raw)
            val whistleDid = json.optStringOrNull(FIELD_WHISTLE_DID) ?: return null
            val orgId = json.optStringOrNull(FIELD_ORG_ID) ?: return null
            PendingWhistle(
                whistleDid = whistleDid,
                orgId = orgId,
                openerDid = json.optStringOrNull(FIELD_OPENER_DID) ?: return null,
                conversationId = json.optStringOrNull(FIELD_CONVERSATION_ID),
                createdAt = json.optLong(FIELD_CREATED_AT, 0L),
                openId = json.optStringOrNull(FIELD_OPEN_ID),
                openConfirmed = json.optBoolean(FIELD_OPEN_CONFIRMED, true),
                openAttempts = json.optInt(FIELD_OPEN_ATTEMPTS, 0),
                openLastAttemptAt = json.optLong(FIELD_OPEN_LAST_ATTEMPT_AT, 0L),
                openGivenUp = json.optBoolean(FIELD_OPEN_GIVEN_UP, false),
                busyUntilAt = json.optLong(FIELD_BUSY_UNTIL_AT, 0L),
                busyResends = json.optInt(FIELD_BUSY_RESENDS, 0),
            )
        } catch (e: JSONException) {
            Logger.w(TAG, "Stored pending whistle is not readable JSON")
            null
        }
    }

    /** Deletes the pending record of [whistleDid], if there is one; the index is keyed by nonce. */
    suspend fun deleteByWhistleDid(whistleDid: String) {
        val nonces = pendingIndexMutex.withLock { readIndex().map { it.first } }
        for (nonce in nonces) {
            if (read(nonce)?.whistleDid == whistleDid) delete(nonce)
        }
    }

    suspend fun delete(nonce: String) = pendingRecordMutex.withLock {
        naviaRepository.removeSecureData(PENDING_WHISTLES_CATEGORY, nonce)
        unindex(nonce)
    }

    /**
     * Drops every pending record past its TTL, index entry included.
     *
     * Held under [pendingIndexMutex] for the whole read-partition-write, not just the write: a
     * store landing between the read and the write would otherwise be erased by the `live` list
     * this computed before that nonce existed.
     */
    suspend fun sweepExpired() = pendingIndexMutex.withLock {
        val now = System.currentTimeMillis()
        val entries = readIndex()
        if (entries.isEmpty()) return@withLock

        val (expired, live) = entries.partition { (_, createdAt) -> now - createdAt > PENDING_WHISTLE_TTL_MS }
        if (expired.isEmpty()) return@withLock

        for ((expiredNonce, _) in expired) {
            naviaRepository.removeSecureData(PENDING_WHISTLES_CATEGORY, expiredNonce)
        }
        writeIndex(live)
        Logger.d(TAG, "Swept ${expired.size} expired pending whistle(s)")
    }

    private suspend fun index(nonce: String, createdAt: Long) = pendingIndexMutex.withLock {
        val entries = readIndex().filterNot { it.first == nonce } + (nonce to createdAt)
        writeIndex(entries)
    }

    private suspend fun unindex(nonce: String) = pendingIndexMutex.withLock {
        val entries = readIndex()
        if (entries.none { it.first == nonce }) return@withLock
        writeIndex(entries.filterNot { it.first == nonce })
    }

    private suspend fun readIndex(): List<Pair<String, Long>> {
        val raw = when (val result = naviaRepository.getSecureData(PENDING_WHISTLES_CATEGORY, PENDING_INDEX_KEY)) {
            is Result.Success -> result.data
            else -> null
        }
        if (raw.isNullOrBlank()) return emptyList()

        return try {
            val array = JSONObject(raw).optJSONArray(FIELD_ENTRIES) ?: return emptyList()
            (0 until array.length()).mapNotNull { index ->
                val entry = array.optJSONObject(index) ?: return@mapNotNull null
                val entryNonce = entry.optStringOrNull(FIELD_NONCE) ?: return@mapNotNull null
                entryNonce to entry.optLong(FIELD_CREATED_AT, 0L)
            }
        } catch (e: JSONException) {
            Logger.w(TAG, "Pending-whistle index is not readable JSON")
            emptyList()
        }
    }

    private suspend fun writeIndex(entries: List<Pair<String, Long>>) {
        val payload = JSONObject().apply {
            put(
                FIELD_ENTRIES,
                JSONArray().apply {
                    entries.forEach { (entryNonce, createdAt) ->
                        put(
                            JSONObject().apply {
                                put(FIELD_NONCE, entryNonce)
                                put(FIELD_CREATED_AT, createdAt)
                            },
                        )
                    }
                },
            )
        }.toString()

        // The store separates insert from update, so upsert means trying the update first.
        val updated = naviaRepository.updateSecureData(PENDING_WHISTLES_CATEGORY, PENDING_INDEX_KEY, payload)
        if (updated !is Result.Success) {
            naviaRepository.storeSecureData(PENDING_WHISTLES_CATEGORY, PENDING_INDEX_KEY, payload)
        }
    }

    // wire format

    private companion object {
        const val PENDING_WHISTLES_CATEGORY = "pending_whistles"

        /**
         * Index key inside the pending category. Cannot collide with a nonce, which is 43
         * base64url characters and never starts with an underscore.
         */
        const val PENDING_INDEX_KEY = "__pending_index"

        /**
         * How long a whistle waits for its accept before the pending record is swept.
         *
         * Seven days rather than the invite flow's 24 hours: an organisation's inbox is staffed on
         * working days, and the whistles protocol explicitly expects a source to sit on a PENDING whistle until
         * somebody picks it up. Sweeping the record does not delete the conversation — it only
         * means a very late accept can no longer be matched.
         */
        const val PENDING_WHISTLE_TTL_MS = 7L * 24L * 60L * 60L * 1000L

        const val FIELD_WHISTLE_DID = "whistle_did"
        const val FIELD_OPENER_DID = "opener_did"
        const val FIELD_CONVERSATION_ID = "conversation_id"
        const val FIELD_CREATED_AT = "created_at"
        const val FIELD_OPEN_ID = "open_id"
        const val FIELD_OPEN_CONFIRMED = "open_confirmed"
        const val FIELD_OPEN_ATTEMPTS = "open_attempts"
        const val FIELD_OPEN_LAST_ATTEMPT_AT = "open_last_attempt_at"
        const val FIELD_OPEN_GIVEN_UP = "open_given_up"
        const val FIELD_BUSY_UNTIL_AT = "busy_until_at"
        const val FIELD_BUSY_RESENDS = "busy_resends"
        const val FIELD_ENTRIES = "entries"
    }
}

/**
 * The pending state a `whistle-open` leaves behind until its accept arrives.
 *
 * The open's own state travels with it: [openId] rebuilds the same envelope for a
 * resend, [openConfirmed] says the mediator took it, [openAttempts] and [openLastAttemptAt]
 * bound the sends, and [openGivenUp] says the attempts ran out and the source was told.
 * [busyUntilAt] is when a `busy` answer lets the open be sent again (0 when none waits) and
 * [busyResends] how many such resends have gone. A record with none of these members is one
 * whose open needs no send.
 */
internal data class PendingWhistle(
    val whistleDid: String,
    val orgId: String,
    val openerDid: String,
    val conversationId: String?,
    val createdAt: Long,
    val openId: String? = null,
    val openConfirmed: Boolean = true,
    val openAttempts: Int = 0,
    val openLastAttemptAt: Long = 0L,
    val openGivenUp: Boolean = false,
    val busyUntilAt: Long = 0L,
    val busyResends: Int = 0,
)
