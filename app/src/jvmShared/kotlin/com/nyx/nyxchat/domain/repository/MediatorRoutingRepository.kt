package com.nyx.nyxchat.domain.repository

import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.websocket.model.AdvertiseRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * The mediator's routing table as this device sees it: which of our DIDs the mediator has to
 * route to this socket, and the call that puts one there.
 *
 * The mediator maps every advertised DID to this device's account in `DIDS_MAP`, which lives in
 * its Postgres-backed store and survives restarts. Advertising a DID that is already mapped to
 * this account is a no-op server-side, so re-advertising is always safe.
 *
 * Separate from [MediatorDidRepository], which owns the socket DID the connection authenticates
 * with. That DID is identified by the connection AUTH on every dial and is never advertised.
 */
interface MediatorRoutingRepository {
    /**
     * Our DID on every conversation stored in Room that can still receive, in this order:
     *
     * 1. our DID on every DIRECT conversation that is not CLOSED. PENDING is included, because the
     *    scanner waits there for the inviter's INVITE-ACCEPT, except a PENDING conversation older
     *    than the invite TTL: the inviter refuses an expired nonce, so that one can never activate;
     * 2. our group DID in every group we belong to.
     *
     * Distinct, blanks dropped. Read-only.
     */
    suspend fun conversationReceiveDids(): List<String>

    /** Our group DIDs in groups we are out of, while their keys are still here. Read-only. */
    suspend fun endedGroupReceiveDids(): List<String>

    /**
     * Those of [conversationReceiveDids] whose PENDING conversation has waited for the inviter's accept longer
     * than [ageMs]. Read-only.
     */
    suspend fun waitingReceiveDids(ageMs: Long): List<String>

    /** When each PENDING conversation of [conversationReceiveDids] leaves it unless the inviter accepts, epoch millis. */
    suspend fun scansEndAt(): List<Long>

    /**
     * Our DID on every PENDING DIRECT conversation that [conversationReceiveDids] left out for its
     * age, from the moment it passes the invite TTL until
     * [com.nyx.nyxchat.constants.AppConstants.Mediator.ATTRIBUTE_PURGE_MS] after that. A row that
     * ages out counts as deleted, and its DID gets the closing advertise (`docs/protocols/push.md`, "Advertise attributes and hints");
     * past that window the mediator holds no wake for it any more.
     *
     * Distinct, blanks dropped. Read-only.
     */
    suspend fun agedOutPendingDids(): List<String>

    /**
     * Whether advertises on the current connection carry attributes, `class` and `wake`: its
     * session lists `push/1` (`docs/protocols/push.md`, "Advertise attributes and hints"). False while there is no connection.
     */
    fun advertisesAttributes(): Boolean

    /**
     * Advertises [did] to the mediator for [request] and suspends until the mediator answers this
     * AUTH or the shared 30 s AUTH timeout elapses. The attributes the advertise carries, on a
     * connection whose session lists `push/1`, are read when it is written
     * (`docs/protocols/push.md`, "Advertise attributes and hints").
     *
     * @return [Result.Success] on the mediator's ACK, or when there was nothing to send for [did];
     *   every other outcome is a [Result.Error].
     */
    suspend fun advertise(did: String, request: AdvertiseRequest): Result<Unit>

    /**
     * Our DID in an ACTIVE direct chat, each time that chat starts or stops taking a ring: a mute
     * set, cleared or run out, a hide or an unhide. The chat's first look emits nothing; the pass
     * on connect covers it. A timed mute emits when it runs out while this is collected.
     */
    fun ringChanges(): Flow<String> = emptyFlow()
}
