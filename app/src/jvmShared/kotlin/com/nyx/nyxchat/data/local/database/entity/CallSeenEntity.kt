package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * The dedupe set of calls (`docs/protocols/calls.md`, "State machine"): the hash of every `call_id` the device has
 * rung, filed, ended or lost a glare on. Clearing the log or a conversation leaves it alone.
 */
@Entity(tableName = "call_seen")
data class CallSeenEntity(
    /** Hex of `sha256(call_id)`. */
    @PrimaryKey
    @ColumnInfo(name = "call_hash")
    val callHash: String,

    /** 1 once an end, a glare loss or a local terminal state is recorded. */
    @ColumnInfo(name = "ended")
    val ended: Boolean,

    /** Local wall clock plus 30 days; pruning only. */
    @ColumnInfo(name = "expires_at")
    val expiresAt: Long,
) {
    override fun toString(): String = "CallSeenEntity(ended=$ended)"
}
