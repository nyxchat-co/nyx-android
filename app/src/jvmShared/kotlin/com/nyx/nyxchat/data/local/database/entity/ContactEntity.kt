package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Room entity representing a contact in the encrypted local database.
 *
 * Stores contact information for users that can be selected for chats.
 * The DID (Decentralized Identifier) is used for DIDComm messaging.
 */
@Entity(
    tableName = "contacts",
    indices = [
        Index(value = ["display_name"]),
        Index(value = ["did"], unique = true),
    ],
)
data class ContactEntity(
    @PrimaryKey
    val id: String,

    @ColumnInfo(name = "display_name")
    val displayName: String,

    // Decentralized Identifier for DIDComm messaging
    @ColumnInfo(name = "did")
    val did: String,

    /** The name the user gave this contact on this phone; it wins over [displayName] and never leaves the phone. */
    @ColumnInfo(name = "nickname")
    val nickname: String? = null,
)
