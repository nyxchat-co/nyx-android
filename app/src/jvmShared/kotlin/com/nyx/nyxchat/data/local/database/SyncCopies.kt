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

/**
 * What a chat that goes, or thirty days, takes: [SYNC_COPY], and every item of a message received, so also a peer's
 * delete relayed to a linked device. Only what this account asks for itself stays owed however long it takes.
 */
internal const val SYNC_PASSING = "(($SYNC_COPY) OR json_extract(item, '$.t') = 'recv')"

/** A peer's delete relayed to a linked device: it outlives the message it takes away, so it is capped on its own. */
internal const val SYNC_RELAYED_DELETE = "json_extract(item, '$.t') = 'recv' AND json_extract(item, '$.inner.type') = '${MessageDeleteCodec.TYPE_MESSAGE_DELETE}'"

/**
 * A row the main device passed on from a linked device, other than a `sent` item: what a chat that goes takes too. A `sent`
 * one goes by [SYNC_COPY], which leaves a delete owed.
 */
internal const val SYNC_RELAYED_STATE = "json_extract(item, '$.relayed') IS NOT NULL AND json_extract(item, '$.t') <> 'sent'"

/** What a row of `sync_outbox` is to the cap of its chat: [SYNC_COPY], [SYNC_RELAYED_DELETE], or neither. */
internal const val KIND_COPY = 1
internal const val KIND_RELAYED_DELETE = 2
