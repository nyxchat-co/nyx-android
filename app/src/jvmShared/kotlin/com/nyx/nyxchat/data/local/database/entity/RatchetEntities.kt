package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

/**
 * The pairwise Olm account of one DID of ours: one account
 * per own DID, never one per app, so two contacts cannot link our pairwise DIDs by a shared
 * identity key.
 *
 * [account] is the account blob of Navia's `RatchetEngine`: a vodozemac pickle sealed under the
 * device-bound pickle key ([com.nyx.nyxchat.data.ratchet.SessionRatchetCryptoProvider]). The table
 * is never exported or transferred ([com.nyx.nyxchat.data.backup.ExportScope.EXCLUDED_TABLES]): a
 * restored device mints new accounts and says so with an `init`.
 */
@Entity(tableName = "ratchet_accounts", primaryKeys = ["our_did"])
data class RatchetAccountEntity(
    @ColumnInfo(name = "our_did")
    val ourDid: String,

    @ColumnInfo(name = "account", typeAffinity = ColumnInfo.BLOB)
    val account: ByteArray,

    @ColumnInfo(name = "created_at")
    val createdAt: Long,
) {
    /** No DID and no blob: a log line or a failed assertion must not print them. */
    override fun toString(): String = "RatchetAccountEntity(account=${account.size} bytes)"

    override fun equals(other: Any?): Boolean = other is RatchetAccountEntity &&
        ourDid == other.ourDid &&
        createdAt == other.createdAt &&
        account.contentEquals(other.account)

    override fun hashCode(): Int = 31 * ourDid.hashCode() + account.contentHashCode()
}

/**
 * One Olm session between [ourDid] and [peerDid]. At most [com.nyx.nyxchat.constants.AppConstants.Ratchet.MAX_SESSIONS_PER_PAIR]
 * rows per pair: a send uses the one that most recently decrypted something, else the newest, so
 * two simultaneous `init`s make two sessions and that rule converges them.
 *
 * @property sessionId the id both sides compute alike
 * @property session the session blob, sealed like [RatchetAccountEntity.account]
 * @property createdAt when this device made the session (epoch ms)
 * @property lastRxAt when the session last decrypted a message (epoch ms), 0 when it never has
 */
@Entity(
    tableName = "ratchet_sessions",
    primaryKeys = ["session_id"],
    indices = [Index(value = ["our_did", "peer_did"])],
)
data class RatchetSessionEntity(
    @ColumnInfo(name = "session_id")
    val sessionId: String,

    @ColumnInfo(name = "our_did")
    val ourDid: String,

    @ColumnInfo(name = "peer_did")
    val peerDid: String,

    @ColumnInfo(name = "session", typeAffinity = ColumnInfo.BLOB)
    val session: ByteArray,

    @ColumnInfo(name = "created_at")
    val createdAt: Long,

    @ColumnInfo(name = "last_rx_at")
    val lastRxAt: Long,
) {
    /** No id, DID or blob. */
    override fun toString(): String = "RatchetSessionEntity(session=${session.size} bytes, createdAt=$createdAt, lastRxAt=$lastRxAt)"

    override fun equals(other: Any?): Boolean = other is RatchetSessionEntity &&
        sessionId == other.sessionId &&
        ourDid == other.ourDid &&
        peerDid == other.peerDid &&
        createdAt == other.createdAt &&
        lastRxAt == other.lastRxAt &&
        session.contentEquals(other.session)

    override fun hashCode(): Int = 31 * sessionId.hashCode() + session.contentHashCode()
}

/**
 * What this DID of ours knows about one peer DID: the pinned identity key and the `init` clocks.
 *
 * The identity key is learned from exactly one of the QR or invite bundle, a proven `init`, or the
 * first pre-key message under a proven envelope when none is pinned; once pinned it changes only
 * through a proven `init`.
 *
 * @property peerIk the pinned identity key (32 bytes), null until one is learned
 * @property lastInitTime the outer `created_time` (seconds) of the newest `init` taken from the
 *   peer, 0 when none: a replayed or older `init` is refused by it
 * @property initSentAt when this device last sent the peer an `init` (epoch ms), 0 when never: the
 *   rate limit of the failure resets
 * @property resendOwed whether the messages the peer may have lost are still to be sent again: set
 *   in the transaction that made the session after an `init` that says so (or after the pre-key
 *   message that answers one of ours), cleared once the resend has run, so a process that dies
 *   in between still owes it at the next connect
 * @property resendHaveUntil what the peer said it still holds up to (epoch ms) for that resend,
 *   null when it named nothing
 * @property helloOwed whether the peer is still to be handed its session with a first frame: set
 *   with the session an accepted `init` made, cleared once the frame is acknowledged
 */
@Entity(tableName = "ratchet_peers", primaryKeys = ["our_did", "peer_did"])
data class RatchetPeerEntity(
    @ColumnInfo(name = "our_did")
    val ourDid: String,

    @ColumnInfo(name = "peer_did")
    val peerDid: String,

    @ColumnInfo(name = "peer_ik", typeAffinity = ColumnInfo.BLOB)
    val peerIk: ByteArray?,

    @ColumnInfo(name = "last_init_time")
    val lastInitTime: Long,

    @ColumnInfo(name = "init_sent_at")
    val initSentAt: Long,

    @ColumnInfo(name = "resend_owed", defaultValue = "0")
    val resendOwed: Boolean = false,

    @ColumnInfo(name = "resend_have_until")
    val resendHaveUntil: Long? = null,

    @ColumnInfo(name = "hello_owed", defaultValue = "0")
    val helloOwed: Boolean = false,
) {
    /** No DID and no key. */
    override fun toString(): String = "RatchetPeerEntity(pinned=${peerIk != null}, lastInitTime=$lastInitTime, initSentAt=$initSentAt, resendOwed=$resendOwed, helloOwed=$helloOwed)"

    override fun equals(other: Any?): Boolean = other is RatchetPeerEntity &&
        ourDid == other.ourDid &&
        peerDid == other.peerDid &&
        lastInitTime == other.lastInitTime &&
        initSentAt == other.initSentAt &&
        resendOwed == other.resendOwed &&
        resendHaveUntil == other.resendHaveUntil &&
        helloOwed == other.helloOwed &&
        (peerIk?.contentEquals(other.peerIk) ?: (other.peerIk == null))

    override fun hashCode(): Int = 31 * (31 * ourDid.hashCode() + peerDid.hashCode()) + (peerIk?.contentHashCode() ?: 0)
}
