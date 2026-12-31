package com.nyx.nyxchat.data.local.database

import com.nyx.nyxchat.domain.control.ChatDeleteCodec
import com.nyx.nyxchat.domain.control.MessageDeleteCodec
import com.nyx.nyxchat.domain.model.DidCommTypes

/**
 * The rows of `sync_outbox` that hold a copy of what was written: a `sent` or `recv` item. Those that ask for a delete or
 * say we left are not among them, as they stay owed however long it takes.
 */
internal const val SYNC_COPY = "json_extract(item, '$.t') IN ('sent', 'recv') AND IFNULL(json_extract(item, '$.inner.type'), '') NOT IN " +
    "('${MessageDeleteCodec.TYPE_MESSAGE_DELETE}', '${ChatDeleteCodec.TYPE_CHAT_DELETE}', '${DidCommTypes.GROUP_LEAVE}', '${DidCommTypes.GROUP_REMOVE}')"
