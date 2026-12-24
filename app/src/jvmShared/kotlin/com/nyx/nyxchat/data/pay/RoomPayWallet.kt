package com.nyx.nyxchat.data.pay

import com.nyx.nyxchat.data.local.database.dao.PayDao
import com.nyx.nyxchat.data.local.database.entity.PayFundedEntity
import com.nyx.nyxchat.data.local.database.entity.PayParkedEntity
import com.nyx.nyxchat.data.local.database.entity.PayPendingIssueEntity
import com.nyx.nyxchat.data.local.database.entity.PayTokenEntity
import com.nyx.nyxchat.domain.pay.FundedMark
import com.nyx.nyxchat.domain.pay.MarkKind
import com.nyx.nyxchat.domain.pay.PayWallet
import com.nyx.nyxchat.domain.pay.PendingBatch
import com.nyx.nyxchat.domain.pay.Reserved
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomPayWallet @Inject constructor(private val dao: PayDao) : PayWallet {
    override suspend fun hasAnyTokens(): Boolean = dao.hasTokens()

    override suspend fun tokenCount(epoch: String): Int = dao.countTokens(epoch)

    override suspend fun reserve(epoch: String, kind: MarkKind, dids: List<String>, via: String?): List<Reserved> = dao.reserveFor(epoch, kind.wire, linkOf(via), dids).map { Reserved(it.token.id, it.did, it.token.token, it.retried, it.shown) }

    override suspend fun settleFund(token: Long, did: String, kind: MarkKind, epoch: String, spent: Boolean, via: String?) = dao.settleFund(token, did, kind.wire, epoch, spent, via, linkOf(via))

    override suspend fun spend(token: Long) {
        dao.spend(token)
    }

    override suspend fun keepFor(token: Long, via: String?) = dao.keepFor(token, linkOf(via))

    override suspend fun release(token: Long) = dao.release(token)

    override suspend fun pending(epoch: String): PendingBatch? = dao.pending(epoch)?.let { PendingBatch(it.state, it.request) }

    override suspend fun savePending(epoch: String, batch: PendingBatch, requestDigest: ByteArray) = dao.putPending(PayPendingIssueEntity(epoch, batch.state, batch.request, requestDigest))

    override suspend fun dropPending(epoch: String) = dao.dropPending(epoch)

    override suspend fun settleIssue(epoch: String, tokens: List<ByteArray>) = dao.settleIssue(epoch, tokens.map { PayTokenEntity(epoch = epoch, token = it, state = PayTokenEntity.FRESH) })

    override suspend fun freeCount(epoch: String): Int = dao.countFree(epoch)

    override suspend fun countFor(epoch: String, via: String?): Int = dao.countFor(epoch, linkOf(via))

    override suspend fun takeFree(epoch: String, count: Int): List<ByteArray> = dao.takeFree(epoch, count).map { it.token }

    override suspend fun addTokens(epoch: String, tokens: List<ByteArray>) = dao.insertTokens(tokens.map { PayTokenEntity(epoch = epoch, token = it, state = PayTokenEntity.FRESH) })

    override suspend fun isFunded(did: String, kind: MarkKind, epoch: String): Boolean = dao.isFunded(did, kind.wire, epoch)

    override suspend fun recordFunded(did: String, kind: MarkKind, epoch: String) = dao.putFunded(PayFundedEntity(did, kind.wire, epoch))

    override suspend fun moveMarks(peer: String, oldOwn: String, via: String?) {
        dao.retagFunded(peer, via)
        dao.dropFundedOf(oldOwn)
    }

    override suspend fun catchUpAt(mailbox: String, epoch: String): Long? = dao.catchUpAt(mailbox, epoch)?.toLongOrNull()

    override suspend fun setCatchUpAt(mailbox: String, epoch: String, at: Long) = dao.putFunded(PayFundedEntity(mailbox, PayFundedEntity.CATCH_UP, epoch, at.toString()))

    override suspend fun keepInviteMark(did: String) = dao.keepInviteMark(did)

    override suspend fun forgetMarks(dids: Collection<String>) {
        dids.distinct().chunked(DIDS_PER_STATEMENT).forEach {
            dao.dropFundedOfAll(it)
            dao.dropParkedOfAll(it)
        }
    }

    override suspend fun forgetMarksVia(mailbox: String) {
        dao.dropFundedVia(mailbox)
        dao.spendAllOf(linkOf(mailbox))
    }

    override suspend fun funded(epoch: String): List<FundedMark> = dao.funded(epoch).mapNotNull { row -> MarkKind.ofWire(row.kind)?.let { FundedMark(row.did, it, row.via) } }

    override suspend fun parkedChats(): Set<String> = dao.parked().toSet()

    override suspend fun setParked(did: String, parked: Boolean) = if (parked) dao.putParked(PayParkedEntity(did)) else dao.dropParked(did)

    override suspend fun dropBefore(epoch: String) {
        dao.dropTokensBefore(epoch)
        dao.dropFundedBefore(epoch)
    }

    /** The link a token is kept for, as its row says it. An invite's mark goes out on the main socket. */
    private fun linkOf(via: String?): String = "@" + (via?.takeUnless { it == FundedMark.INVITE } ?: "main")

    private companion object {
        /** Stays under SQLite's limit on bound variables in one statement. */
        const val DIDS_PER_STATEMENT = 500
    }
}
