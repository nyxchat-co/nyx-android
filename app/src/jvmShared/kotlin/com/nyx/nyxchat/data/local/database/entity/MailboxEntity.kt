package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * One mailbox of the maximum anonymity mode (`docs/protocols/mailboxes.md`): the pairwise DID that
 * is its own mediator account, with its own socket, queue and limits.
 *
 * [conversation] is the chat it carries, null while an invite that has no chat yet holds it.
 * [wakeKey] is the key of its wake log tags, base64url of 32 bytes. [state] is a
 * [com.nyx.nyxchat.data.whistle.MailboxState] name. [established] is whether the mediator has
 * accepted its AUTH, which lowers the proof of work of the next one; [lastAuthAt] is when that
 * last happened, in milliseconds. [gen] is the number of times a restore has put this row on a
 * new phone. [replaces] is the DID of the chat this mailbox took over from, until that DID is closed:
 * [rebindSentAt] is when the `did-rebind` last went out, [confirmedAt] when the contact answered on this
 * mailbox (0 before), and [oldCloseAt] when the old DID may be closed, in milliseconds.
 * [movesTo] is the DID this mailbox's chat moves back to when the level is lower, until the mailbox is closed: [rebindSentAt], [confirmedAt]
 * and [oldCloseAt] then describe that move, and a row has [replaces] or [movesTo], never both.
 * [renewEpoch] is the pay epoch whose renewal due time [renewNotBefore] is (milliseconds), drawn once per epoch;
 * it lives here, in the encrypted database, because a value derived from the DID must not sit in the preferences a
 * process reads before the PIN.
 */
@Entity(tableName = "mailboxes")
data class MailboxEntity(
    @PrimaryKey
    @ColumnInfo(name = "did")
    val did: String,

    @ColumnInfo(name = "conversation")
    val conversation: String? = null,

    @ColumnInfo(name = "wake_key")
    val wakeKey: String,

    @ColumnInfo(name = "state")
    val state: String,

    @ColumnInfo(name = "established", defaultValue = "0")
    val established: Boolean = false,

    @ColumnInfo(name = "last_auth_at", defaultValue = "0")
    val lastAuthAt: Long = 0L,

    @ColumnInfo(name = "last_traffic_at", defaultValue = "0")
    val lastTrafficAt: Long = 0L,

    @ColumnInfo(name = "gen", defaultValue = "0")
    val gen: Int = 0,

    @ColumnInfo(name = "replaces")
    val replaces: String? = null,

    @ColumnInfo(name = "rebind_sent_at", defaultValue = "0")
    val rebindSentAt: Long = 0L,

    @ColumnInfo(name = "confirmed_at", defaultValue = "0")
    val confirmedAt: Long = 0L,

    @ColumnInfo(name = "old_close_at", defaultValue = "0")
    val oldCloseAt: Long = 0L,

    @ColumnInfo(name = "moves_to")
    val movesTo: String? = null,

    @ColumnInfo(name = "renew_epoch")
    val renewEpoch: String? = null,

    @ColumnInfo(name = "renew_not_before", defaultValue = "0")
    val renewNotBefore: Long = 0L,
) {
    /** The ids and the key would still name a contact; none is printed. */
    override fun toString(): String = "MailboxEntity(state=$state)"
}
