package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * What the app keeps of its own account once the data keys are open, which nothing on the lock
 * screen needs: the display name and avatar the user chose, the revision of that name and the DID the mediator
 * socket authenticates with. One row, `id` always 0; each column is set on its own ([AccountDao]).
 *
 * The row is not exported as a table: a backup carries these values in its settings record, except the wake padding seed.
 */
@Entity(tableName = "account")
data class AccountEntity(
    @PrimaryKey
    val id: Int = ROW_ID,

    @ColumnInfo(name = "display_name")
    val displayName: String?,

    @ColumnInfo(name = "avatar")
    val avatar: String?,

    @ColumnInfo(name = "mediator_did")
    val mediatorDid: String?,

    /** The revision of [displayName] as peers hold it: 0 until it is first changed. */
    @ColumnInfo(name = "name_rev", defaultValue = "0")
    val nameRev: Long = 0,

    /** The revision of our picture ([AccountAvatarEntity]) as peers hold it: 0 until it is first set. */
    @ColumnInfo(name = "avatar_rev", defaultValue = "0")
    val avatarRev: Long = 0,

    /** The seed the closed app's wake store derives its padding slots from, base64url; made once, never exported. */
    @ColumnInfo(name = "wake_pad_seed")
    val wakePadSeed: String? = null,
) {
    override fun toString(): String = "AccountEntity()"

    companion object {
        const val ROW_ID = 0
    }
}
