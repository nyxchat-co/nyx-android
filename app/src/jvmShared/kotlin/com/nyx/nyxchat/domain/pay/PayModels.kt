package com.nyx.nyxchat.domain.pay

import java.time.LocalDate

/** What a mark lets through: forwards to the DID, ring relays to it, or the DID may open a group-call room. */
enum class MarkKind(val wire: String) {
    IN("in"),
    RING("ring"),

    /** The starter's own DID may open a group-call room; joining needs nothing. */
    ROOM("room"),
    ;

    companion object {
        fun ofWire(wire: String): MarkKind? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * What the issuer takes as proof of an entitlement. [kind] is the issuer's wire word (`play`,
 * `apple` or `code`); [value] is a purchase token or a code, so [toString] names neither. [unacknowledged]
 * marks a store purchase the store has not seen acknowledged: the issuer does that, so it must be shown one.
 * [renewable] is false for the free month, which nobody can pay on.
 */
class Credential(val kind: String, val value: String, val unacknowledged: Boolean = false, val renewable: Boolean = true) {
    override fun toString(): String = "Credential(kind=$kind)"
}

/** The wire kind of an activation code, and of the free month, which is a code of the install's own. */
const val CODE_KIND = "code"

/**
 * A source of credentials the issuer may accept: the store purchase and the codes the
 * person entered. The engine tries them in order and stops at the first that is entitled.
 */
fun interface EntitlementSource {
    suspend fun credentials(): List<Credential>
}

/** A keys document that passed verification: [json] as served, and what the engine reads of it. */
class VerifiedKeys(val json: String, val version: Long, val batch: Int, val epochs: Set<String>, val expiresAtSeconds: Long)

/** One batch of blinded tokens: the [request] for the issuer and the secret [state] to unblind its answer. */
class BlindedBatch(val request: ByteArray, val state: ByteArray)

/** A call into the payment crypto failed; [code] is the stable lower-case word of the failure. */
class PayCryptoException(val code: String) : Exception(code) {
    companion object {
        const val ROLLBACK = "rollback"
        const val EXPIRED = "expired"
        const val NOT_SIGNED = "not_signed"
        const val BAD_STATE = "bad_state"
    }
}

/** The payment crypto of navia: stateless, nothing is stored by it. */
interface PayCrypto {
    /** @throws PayCryptoException when the document is not signed, malformed, expired or older than [minVersion]. */
    fun verifyKeys(json: String, directoryKey: ByteArray, minVersion: Long, nowSeconds: Long): VerifiedKeys

    /** @throws PayCryptoException */
    fun blind(json: String, directoryKey: ByteArray, minVersion: Long, nowSeconds: Long, epoch: String, count: Int): BlindedBatch

    /** @throws PayCryptoException */
    fun finalize(state: ByteArray, response: ByteArray): List<ByteArray>
}

/** The directory keys this build trusts. */
fun interface PayDirectoryKeys {
    /** The key that signed [json], or null when the document names none this build trusts. */
    fun keyFor(json: String): ByteArray?
}

/** Where the keys document comes from, over whatever route the person's setting allows. */
fun interface PayKeysSource {
    /** The document exactly as served, or null when no route answered. */
    suspend fun fetch(): String?
}

/** What survives a restart: the last accepted keys document, the highest version seen, the lapse flag and the drawn renewal times (a mailbox's with the mailbox). */
interface PayStateStore {
    val document: String?
    val highestVersion: Long
    var lapsed: Boolean

    fun accept(json: String, version: Long)

    /** The time (epoch milliseconds) a renewal under [key] may not start before, once drawn. */
    fun notBefore(key: String): Long?

    fun setNotBefore(key: String, at: Long)

    /** Whose request the pending batch of [epoch] is: the hash of the credential it was blinded for, written before the request is first sent. */
    fun pendingOwner(epoch: String): String?

    fun setPendingOwner(epoch: String, owner: String)

    fun clearPendingOwner(epoch: String)

    /** How many tokens of [epoch] this main device has handed to the linked device [deviceId]. */
    fun given(deviceId: String, epoch: String): Int

    fun setGiven(deviceId: String, epoch: String, count: Int)

    /** The time a renewal of [mailbox] for [epoch] may not start before, once drawn: kept with the mailbox, never in the preferences. */
    suspend fun mailboxNotBefore(mailbox: String, epoch: String): Long?

    suspend fun setMailboxNotBefore(mailbox: String, epoch: String, at: Long)

    /** The first day not paid, as the issuer last said it for credentials of [kind]. */
    fun paidThrough(kind: String): LocalDate?

    fun setPaidThrough(kind: String, date: LocalDate)

    /** The tag (SHA-256 hex of the value) of the kept code the issuer said never ends, null when none does. */
    var lifetimeOwner: String?

    /** Whether the issuer had given its share of batches for [epoch] and would sign no more (`already_issued`). */
    fun usedUp(epoch: String): Boolean

    fun setUsedUp(epoch: String, usedUp: Boolean)
}

/** What the issuer answered to one batch request. */
sealed interface IssueReply {
    /** [paidThrough] is the first day not paid, when the issuer says it. */
    class Signed(val response: ByteArray, val paidThrough: LocalDate? = null) : IssueReply

    /** The issuer refused with [code] (`not_entitled`, `too_early`, `already_issued`, `rate_limited`, `bad_request`, `unavailable`). */
    class Refused(val code: String) : IssueReply

    /** No route reached the issuer. */
    data object Unreachable : IssueReply
}

/** Posts a batch request to the issuer. */
fun interface IssueTransport {
    suspend fun post(credential: Credential, epoch: String, request: ByteArray): IssueReply
}

/** What the mediator answered to a `fund` frame. */
sealed interface FundReply {
    /** One word for each item, in order: `ok`, `already`, `spent`, `invalid`, `gone`. */
    class Results(val words: List<String>) : FundReply

    /** The frame was refused whole by the rate limit: it was read, and no token was taken. */
    data object RateLimited : FundReply

    /** The frame was written and nobody can say what became of it: no answer, a lost connection, or a store that failed part of the way. */
    data object Unavailable : FundReply

    /** Nothing was written. */
    data object NotSent : FundReply
}

/** Sends `fund` frames: on the main connection, or on the link of the mailbox [fund] is told to go through. */
interface FundTransport {
    /** The month by the mediator's clock on the link of the mailbox [via], or on the main connection when it is null; null while that one is down. */
    fun sessionEpoch(via: String? = null): String?

    /** @param via the mailbox whose own link carries the frame, and no other; null for the main connection */
    suspend fun fund(items: List<FundItem>, via: String?): FundReply

    /** Whether [did] is a mailbox DID, whose frames go on its own link. */
    suspend fun isMailbox(did: String): Boolean
}

class FundItem(val did: String, val kind: MarkKind, val token: ByteArray) {
    override fun toString(): String = "FundItem(kind=$kind)"
}
