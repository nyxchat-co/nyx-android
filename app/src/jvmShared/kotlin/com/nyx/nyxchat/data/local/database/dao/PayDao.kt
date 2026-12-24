package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.nyx.nyxchat.data.local.database.entity.PayCodeEntity
import com.nyx.nyxchat.data.local.database.entity.PayFundedEntity
import com.nyx.nyxchat.data.local.database.entity.PayParkedEntity
import com.nyx.nyxchat.data.local.database.entity.PayPendingIssueEntity
import com.nyx.nyxchat.data.local.database.entity.PayTokenEntity
import com.nyx.nyxchat.domain.pay.FundedMark
import kotlinx.coroutines.flow.Flow

/** A token held for [did]; [retried] says the reservation was there before this call, so an earlier send of the token may have got through, and [shown] that its link has shown it before. */
class TokenReservation(val did: String, val token: PayTokenEntity, val retried: Boolean, val shown: Boolean) {
    override fun toString(): String = "TokenReservation(retried=$retried, shown=$shown)"
}

/** The wallet: tokens, the batch in flight, the marks this device set, and the entered codes. */
@Dao
interface PayDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTokens(tokens: List<PayTokenEntity>)

    @Query("SELECT COUNT(*) FROM pay_tokens WHERE epoch = :epoch")
    suspend fun countTokens(epoch: String): Int

    @Query("SELECT COUNT(*) FROM pay_tokens WHERE epoch = :epoch AND state = 'FRESH'")
    fun observeFreshCount(epoch: String): Flow<Int>

    @Query("SELECT EXISTS(SELECT 1 FROM pay_tokens)")
    suspend fun hasTokens(): Boolean

    @Query("SELECT * FROM pay_tokens WHERE epoch = :epoch AND state = 'FRESH' AND reserved_did = :did AND reserved_kind = :kind ORDER BY id LIMIT 1")
    suspend fun reservedFor(epoch: String, did: String, kind: String): PayTokenEntity?

    /** A token the link of [kept] (`@link`) has shown and that came back. */
    @Query("SELECT * FROM pay_tokens WHERE epoch = :epoch AND state = 'FRESH' AND reserved_did = '' AND reserved_kind = :kept ORDER BY id LIMIT 1")
    suspend fun nextKept(epoch: String, kept: String): PayTokenEntity?

    /** The highest id first: 1.0 took the lowest and gave them back without a word of the link that showed them, so any of those come last. */
    @Query("SELECT * FROM pay_tokens WHERE epoch = :epoch AND state = 'FRESH' AND reserved_did IS NULL ORDER BY id DESC LIMIT 1")
    suspend fun nextUnreserved(epoch: String): PayTokenEntity?

    @Query("SELECT COUNT(*) FROM pay_tokens WHERE epoch = :epoch AND state = 'FRESH' AND reserved_did IS NULL")
    suspend fun countFree(epoch: String): Int

    @Query("SELECT COUNT(*) FROM pay_tokens WHERE epoch = :epoch AND state = 'FRESH' AND (reserved_did IS NULL OR reserved_did = '' AND reserved_kind = :kept)")
    suspend fun countFor(epoch: String, kept: String): Int

    @Query("SELECT * FROM pay_tokens WHERE epoch = :epoch AND state = 'FRESH' AND reserved_did IS NULL ORDER BY id DESC LIMIT :count")
    suspend fun free(epoch: String, count: Int): List<PayTokenEntity>

    @Query("DELETE FROM pay_tokens WHERE id IN (:ids)")
    suspend fun deleteTokens(ids: List<Long>)

    /** Takes up to [count] unreserved tokens out of the wallet, to hand them to another device. */
    @Transaction
    suspend fun takeFree(epoch: String, count: Int): List<PayTokenEntity> = free(epoch, count).also { rows -> deleteTokens(rows.map { it.id }) }

    @Query("UPDATE pay_tokens SET reserved_did = :did, reserved_kind = :kind WHERE id = :id AND state = 'FRESH'")
    suspend fun reserve(id: Long, did: String, kind: String)

    @Query("UPDATE pay_tokens SET reserved_did = NULL, reserved_kind = NULL WHERE id = :id AND state = 'FRESH'")
    suspend fun release(id: Long)

    /** Keeps the token for the link of [kept], which has shown it. */
    @Query("UPDATE pay_tokens SET reserved_did = '', reserved_kind = :kept WHERE id = :id AND state = 'FRESH'")
    suspend fun keepFor(id: Long, kept: String)

    /** Ends every token only the link of [kept] may show, whether a DID holds it or not: that link is closed for good. */
    @Query("UPDATE pay_tokens SET state = 'SPENT', reserved_did = NULL, reserved_kind = NULL WHERE substr(reserved_kind, -length(:kept)) = :kept")
    suspend fun spendAllOf(kept: String)

    /**
     * A token for each of [dids], in order: the one already reserved for that DID, kind and link ([kept], `@link`), which says
     * the DID was asked for before, or else one that link has shown, or else the next unreserved one, which is reserved for it
     * now. A DID with none is left out, and the ones after it still get theirs.
     */
    @Transaction
    suspend fun reserveFor(epoch: String, kind: String, kept: String, dids: List<String>): List<TokenReservation> = dids.mapNotNull { did ->
        reservedFor(epoch, did, kind + kept)?.let { return@mapNotNull TokenReservation(did, it, retried = true, shown = true) }
        val shown = nextKept(epoch, kept)
        val token = shown ?: nextUnreserved(epoch) ?: return@mapNotNull null
        reserve(token.id, did, kind + kept)
        TokenReservation(did, token, retried = false, shown = shown != null)
    }

    /** The mark of [did] and the end of the token's reservation in one step: the token is gone when [spent], kept for its link when not. */
    @Transaction
    suspend fun settleFund(id: Long, did: String, kind: String, epoch: String, spent: Boolean, via: String?, kept: String) {
        if (spent) spend(id) else keepFor(id, kept)
        putFunded(PayFundedEntity(did, kind, epoch, via))
    }

    @Query("UPDATE pay_tokens SET state = 'SPENT' WHERE id = :id AND state = 'FRESH'")
    suspend fun spend(id: Long): Int

    @Query("DELETE FROM pay_tokens WHERE epoch < :epoch")
    suspend fun dropTokensBefore(epoch: String)

    @Query("SELECT * FROM pay_pending_issue WHERE epoch = :epoch")
    suspend fun pending(epoch: String): PayPendingIssueEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putPending(row: PayPendingIssueEntity)

    @Query("DELETE FROM pay_pending_issue WHERE epoch = :epoch")
    suspend fun dropPending(epoch: String)

    /** Stores the tokens and clears the pending row together, so a crash never leaves a state that was already turned into tokens. */
    @Transaction
    suspend fun settleIssue(epoch: String, tokens: List<PayTokenEntity>) {
        insertTokens(tokens)
        dropPending(epoch)
    }

    @Query("SELECT EXISTS(SELECT 1 FROM pay_funded WHERE did = :did AND kind = :kind AND epoch = :epoch)")
    suspend fun isFunded(did: String, kind: String, epoch: String): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun putFunded(row: PayFundedEntity)

    /** The time kept in a row of [PayFundedEntity.CATCH_UP]. */
    @Query("SELECT via FROM pay_funded WHERE did = :mailbox AND kind = '${PayFundedEntity.CATCH_UP}' AND epoch = :epoch")
    suspend fun catchUpAt(mailbox: String, epoch: String): String?

    @Query("DELETE FROM pay_funded WHERE epoch < :epoch")
    suspend fun dropFundedBefore(epoch: String)

    @Query("UPDATE pay_funded SET via = :via WHERE did = :did")
    suspend fun retagFunded(did: String, via: String?)

    @Query("UPDATE pay_funded SET via = NULL WHERE did = :did AND via = '${FundedMark.INVITE}'")
    suspend fun keepInviteMark(did: String)

    @Query("DELETE FROM pay_funded WHERE did = :did")
    suspend fun dropFundedOf(did: String)

    @Query("DELETE FROM pay_funded WHERE did IN (:dids)")
    suspend fun dropFundedOfAll(dids: List<String>)

    /** The marks that went out on the link of [mailbox], and the mark on the mailbox itself. */
    @Query("DELETE FROM pay_funded WHERE via = :mailbox OR did = :mailbox")
    suspend fun dropFundedVia(mailbox: String)

    @Query("DELETE FROM pay_parked WHERE did IN (:dids)")
    suspend fun dropParkedOfAll(dids: List<String>)

    @Query("SELECT * FROM pay_funded WHERE epoch = :epoch")
    suspend fun funded(epoch: String): List<PayFundedEntity>

    @Query("SELECT did FROM pay_parked")
    suspend fun parked(): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun putParked(row: PayParkedEntity)

    @Query("DELETE FROM pay_parked WHERE did = :did")
    suspend fun dropParked(did: String)

    /** The codes the person redeemed: credentials of this device. A family payer's own slot codes are not, and are left out. */
    @Query("SELECT * FROM pay_codes WHERE kind <> 'slot' ORDER BY rowid")
    suspend fun codes(): List<PayCodeEntity>

    /** The codes a family payer made to hand to members. */
    @Query("SELECT * FROM pay_codes WHERE kind = 'slot' ORDER BY rowid")
    suspend fun slotCodes(): List<PayCodeEntity>

    @Query("DELETE FROM pay_codes WHERE kind = :kind AND code = :code")
    suspend fun dropCode(kind: String, code: String)

    @Query("DELETE FROM pay_codes WHERE kind = :kind")
    suspend fun dropCodes(kind: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun putCode(row: PayCodeEntity)
}
