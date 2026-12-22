package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.domain.model.ReplyToCodec

/**
 * Files the quotes of [conversationId] that name [fromDid] as the author of what they quote under
 * [toDid]. A quote names its original by the DID the original travelled under, so after the messages
 * are filed under [toDid] a quote that still said [fromDid] would no longer find them.
 */
internal suspend fun MessageDao.rebindQuotes(conversationId: String, fromDid: String, toDid: String) {
    for (row in getQuotingRowsOf(conversationId)) {
        val quote = ReplyToCodec.decode(row.replyQuote) ?: continue
        if (quote.senderId != fromDid) continue
        updateReplyQuote(row.id, ReplyToCodec.encode(quote.copy(senderId = toDid)))
    }
}

/** Files what [fromDid] sent in [conversationId], its tombstones, reactions and quotes under [toDid]: the DID moved. */
internal suspend fun MessageDao.rebindSender(conversationId: String, fromDid: String, toDid: String) {
    reassignWireSender(conversationId, fromDid, toDid)
    reassignTombstoneSender(conversationId, fromDid, toDid)
    reassignReactor(conversationId, listOf(fromDid), toDid)
    rebindQuotes(conversationId, fromDid, toDid)
}
