package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * A closing (`nyx-close/v1`) a linked device signed for one of its DIDs, which the main device presents to the mediator once the device is
 * removed (protocol 7.6, "Closings of a linked device"). [via] is the DID of ours whose socket presents it, [account] marks the device's
 * account DID and [link] its DID of our link pair, and [owedAt] is when it is next to be presented (see HeldClosing). Never exported.
 */
@Entity(tableName = "device_closings", primaryKeys = ["did"])
data class DeviceClosingEntity(
    @ColumnInfo(name = "did")
    val did: String,

    @ColumnInfo(name = "own_device_id")
    val ownDeviceId: String,

    @ColumnInfo(name = "via")
    val via: String,

    @ColumnInfo(name = "sig")
    val sig: ByteArray,

    @ColumnInfo(name = "account")
    val account: Boolean,

    @ColumnInfo(name = "link")
    val link: Boolean = false,

    @ColumnInfo(name = "owed_at")
    val owedAt: Long? = null,
) {
    override fun toString(): String = "DeviceClosingEntity([REDACTED])"
}
