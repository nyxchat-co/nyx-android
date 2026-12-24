package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One anonymous subscription token of an epoch (`docs/protocols/pay.md`). It is a bearer secret:
 * [toString] names nothing of it, and the row is never exported: a copy on another device would race
 * this one for the same token.
 *
 * Before a token goes out in a `fund` frame it is reserved for one DID, and for one kind and link ([reservedDid],
 * [reservedKind] as `kind@link`, the link being `main` or a mailbox DID), and the reservation is written first. A
 * reserved token is only ever sent for that DID on that link again, so a `spent` answer to a repeat of the send can be
 * read as "our earlier send got through". One that came back holds an empty [reservedDid] and `@link`: no other link may
 * show it. A kind with no link is a reservation of 1.0, which did not say where the token was shown: it is never sent again.
 */
@Entity(tableName = "pay_tokens", indices = [Index(value = ["token"], unique = true), Index(value = ["epoch", "state"])])
data class PayTokenEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    @ColumnInfo(name = "epoch")
    val epoch: String,

    @ColumnInfo(name = "token", typeAffinity = ColumnInfo.BLOB)
    val token: ByteArray,

    @ColumnInfo(name = "state")
    val state: String,

    @ColumnInfo(name = "reserved_did")
    val reservedDid: String? = null,

    @ColumnInfo(name = "reserved_kind")
    val reservedKind: String? = null,
) {
    override fun toString(): String = "PayTokenEntity(epoch=$epoch, state=$state)"

    override fun equals(other: Any?): Boolean = other is PayTokenEntity && id == other.id && epoch == other.epoch && state == other.state && reservedDid == other.reservedDid && reservedKind == other.reservedKind && token.contentEquals(other.token)

    override fun hashCode(): Int = 31 * (31 * (31 * id.hashCode() + epoch.hashCode()) + state.hashCode()) + token.contentHashCode()

    companion object {
        const val FRESH = "FRESH"
        const val SPENT = "SPENT"
    }
}

/**
 * The batch of an epoch that was blinded and may or may not have reached the issuer: the blinding
 * [state] (secrets), the exact [request] to post again, and the SHA-256 of it. At most one per epoch;
 * never exported.
 */
@Entity(tableName = "pay_pending_issue")
data class PayPendingIssueEntity(
    @PrimaryKey
    @ColumnInfo(name = "epoch")
    val epoch: String,

    @ColumnInfo(name = "state", typeAffinity = ColumnInfo.BLOB)
    val state: ByteArray,

    @ColumnInfo(name = "request", typeAffinity = ColumnInfo.BLOB)
    val request: ByteArray,

    @ColumnInfo(name = "request_digest", typeAffinity = ColumnInfo.BLOB)
    val requestDigest: ByteArray,
) {
    override fun toString(): String = "PayPendingIssueEntity(epoch=$epoch)"

    override fun equals(other: Any?): Boolean = other is PayPendingIssueEntity && epoch == other.epoch && state.contentEquals(other.state) && request.contentEquals(other.request) && requestDigest.contentEquals(other.requestDigest)

    override fun hashCode(): Int = 31 * (31 * (31 * epoch.hashCode() + state.contentHashCode()) + request.contentHashCode()) + requestDigest.contentHashCode()
}

/** The mark this device put on a DID for an epoch, so a DID is not funded twice; never exported. */
@Entity(tableName = "pay_funded", primaryKeys = ["did", "kind", "epoch"])
data class PayFundedEntity(
    @ColumnInfo(name = "did")
    val did: String,

    @ColumnInfo(name = "kind")
    val kind: String,

    @ColumnInfo(name = "epoch")
    val epoch: String,

    /** The mailbox whose link carried the mark, so its renewal goes on that link too; null for the main socket, `invite` for an open invite of ours. */
    @ColumnInfo(name = "via")
    val via: String? = null,
) {
    override fun toString(): String = "PayFundedEntity(kind=$kind, epoch=$epoch)"

    companion object {
        /** The [kind] of a row that is no mark: [via] holds the time, epoch millis, the marks of the mailbox [did] wait for. */
        const val CATCH_UP = "catchup"
    }
}

/** A chat whose last send found no token to pay for it, so its notice survives a restart; never exported. */
@Entity(tableName = "pay_parked")
data class PayParkedEntity(
    @PrimaryKey
    @ColumnInfo(name = "did")
    val did: String,
) {
    override fun toString(): String = "PayParkedEntity()"
}

/** An activation code or family code the person entered; the issuer takes it as the credential of a batch. */
@Entity(tableName = "pay_codes", primaryKeys = ["kind", "code"])
data class PayCodeEntity(
    @ColumnInfo(name = "kind")
    val kind: String,

    @ColumnInfo(name = "code")
    val code: String,
) {
    override fun toString(): String = "PayCodeEntity(kind=$kind)"

    companion object {
        const val FAMILY = "family"

        /** The code of the free month: the install's own, kept as the mark that the month was started. */
        const val TRIAL = "trial"
    }
}
