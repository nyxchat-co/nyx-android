package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * The newest signed device list of one root: a peer's ([own] false) or the one this account signs
 * for a root of ours ([own] true). [blob] is the list as it travels, so a main device can send it
 * on; [tag] is its `dl`.
 */
@Entity(tableName = "device_lists", primaryKeys = ["root_did"])
data class DeviceListEntity(
    @ColumnInfo(name = "root_did")
    val rootDid: String,

    @ColumnInfo(name = "own")
    val own: Boolean,

    @ColumnInfo(name = "version")
    val version: Long,

    @ColumnInfo(name = "tag")
    val tag: String,

    @ColumnInfo(name = "blob", typeAffinity = ColumnInfo.BLOB)
    val blob: ByteArray,
) {
    override fun toString(): String = "DeviceListEntity(own=$own, version=$version)"

    override fun equals(other: Any?): Boolean = other is DeviceListEntity &&
        rootDid == other.rootDid &&
        own == other.own &&
        version == other.version &&
        tag == other.tag &&
        blob.contentEquals(other.blob)

    override fun hashCode(): Int = 31 * rootDid.hashCode() + blob.contentHashCode()
}

/**
 * One device DID of a root. A DID is in the list of one root only. [thisDevice] marks the DID this
 * install speaks as under one of our roots. [provisional] is a DID a `devices` row named and the DID
 * itself has not yet vouched for; a list the device sends in band replaces that claim. A retired
 * DID ([retiredAt] set) is never mapped to its root again, and its frames are dropped.
 */
@Entity(
    tableName = "devices",
    primaryKeys = ["device_did"],
    indices = [Index(value = ["root_did"])],
)
data class DeviceEntity(
    @ColumnInfo(name = "device_did")
    val deviceDid: String,

    @ColumnInfo(name = "root_did")
    val rootDid: String,

    @ColumnInfo(name = "ik", typeAffinity = ColumnInfo.BLOB)
    val ik: ByteArray?,

    @ColumnInfo(name = "this_device", defaultValue = "0")
    val thisDevice: Boolean = false,

    @ColumnInfo(name = "provisional", defaultValue = "0")
    val provisional: Boolean = false,

    @ColumnInfo(name = "retired_at")
    val retiredAt: Long? = null,

    /** On the main device, the linked device of this account that minted this DID under one of our roots; null for a peer's device. */
    @ColumnInfo(name = "owner_device_id")
    val ownerDeviceId: String? = null,
) {
    override fun toString(): String = "DeviceEntity(thisDevice=$thisDevice, provisional=$provisional, retired=${retiredAt != null})"

    override fun equals(other: Any?): Boolean = other is DeviceEntity &&
        deviceDid == other.deviceDid &&
        rootDid == other.rootDid &&
        thisDevice == other.thisDevice &&
        provisional == other.provisional &&
        retiredAt == other.retiredAt &&
        ownerDeviceId == other.ownerDeviceId &&
        (ik?.contentEquals(other.ik) ?: (other.ik == null))

    override fun hashCode(): Int = 31 * deviceDid.hashCode() + (ik?.contentHashCode() ?: 0)
}

/**
 * A bundle another device parked with us: [ownerDid] says it may start a session to it with
 * [otk] and [kem] (and the identity key we pinned for it), as [ourDid] (a DID of ours it wrote to).
 * One per pair, replaced by the next. Never exported.
 */
@Entity(tableName = "spares_in", primaryKeys = ["our_did", "owner_did"])
data class SpareInEntity(
    @ColumnInfo(name = "our_did")
    val ourDid: String,

    @ColumnInfo(name = "owner_did")
    val ownerDid: String,

    @ColumnInfo(name = "otk", typeAffinity = ColumnInfo.BLOB)
    val otk: ByteArray,

    @ColumnInfo(name = "kem", typeAffinity = ColumnInfo.BLOB)
    val kem: ByteArray,

    @ColumnInfo(name = "caps")
    val caps: Int,

    @ColumnInfo(name = "received_at")
    val receivedAt: Long,
) {
    override fun toString(): String = "SpareInEntity(caps=$caps)"

    override fun equals(other: Any?): Boolean = other is SpareInEntity &&
        ourDid == other.ourDid &&
        ownerDid == other.ownerDid &&
        caps == other.caps &&
        receivedAt == other.receivedAt &&
        otk.contentEquals(other.otk) &&
        kem.contentEquals(other.kem)

    override fun hashCode(): Int = 31 * ourDid.hashCode() + ownerDid.hashCode()
}

/**
 * The bundle [ourDid] parked with the root [peerRootDid] in [conversationId], by its one-time key. A
 * session from any device of that root consumes it, and the row then goes with a new one owed.
 * Never exported.
 */
@Entity(tableName = "spares_out", primaryKeys = ["our_did", "peer_root_did"])
data class SpareOutEntity(
    @ColumnInfo(name = "our_did")
    val ourDid: String,

    @ColumnInfo(name = "peer_root_did")
    val peerRootDid: String,

    @ColumnInfo(name = "conversation_id")
    val conversationId: String,

    @ColumnInfo(name = "otk", typeAffinity = ColumnInfo.BLOB)
    val otk: ByteArray,

    @ColumnInfo(name = "sent_at")
    val sentAt: Long,
) {
    override fun toString(): String = "SpareOutEntity(sentAt=$sentAt)"

    override fun equals(other: Any?): Boolean = other is SpareOutEntity &&
        ourDid == other.ourDid &&
        peerRootDid == other.peerRootDid &&
        conversationId == other.conversationId &&
        sentAt == other.sentAt &&
        otk.contentEquals(other.otk)

    override fun hashCode(): Int = 31 * ourDid.hashCode() + peerRootDid.hashCode()
}

/**
 * One other device of this account and the link pair that reaches it. [main] says this other
 * device is the main one; a single-device account has no row.
 */
@Entity(tableName = "own_devices", primaryKeys = ["id"])
data class OwnDeviceEntity(
    @ColumnInfo(name = "id")
    val id: String,

    @ColumnInfo(name = "name")
    val name: String,

    @ColumnInfo(name = "platform")
    val platform: String,

    @ColumnInfo(name = "main")
    val main: Boolean,

    @ColumnInfo(name = "link_our_did")
    val linkOurDid: String,

    @ColumnInfo(name = "link_peer_did")
    val linkPeerDid: String,
) {
    override fun toString(): String = "OwnDeviceEntity(main=$main)"
}

/**
 * A linked device the main device removed and has not yet reached: the `unlink` is still owed over its link pair
 * ([linkOurDid], [linkPeerDid]) until the mediator takes it, and the pair stays open until then. Never exported.
 */
@Entity(tableName = "pending_unlinks", primaryKeys = ["own_device_id"])
data class PendingUnlinkEntity(
    @ColumnInfo(name = "own_device_id")
    val ownDeviceId: String,

    @ColumnInfo(name = "link_our_did")
    val linkOurDid: String,

    @ColumnInfo(name = "link_peer_did")
    val linkPeerDid: String,
) {
    override fun toString(): String = "PendingUnlinkEntity([REDACTED])"
}

/**
 * A `sync` item owed to one other device, sent over its link pair. Never exported.
 */
@Entity(
    tableName = "sync_outbox",
    foreignKeys = [
        ForeignKey(
            entity = OwnDeviceEntity::class,
            parentColumns = ["id"],
            childColumns = ["own_device_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["own_device_id"])],
)
data class SyncOutboxEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    @ColumnInfo(name = "own_device_id")
    val ownDeviceId: String,

    @ColumnInfo(name = "item")
    val item: String,

    @ColumnInfo(name = "queued_at")
    val queuedAt: Long,
) {
    override fun toString(): String = "SyncOutboxEntity(queuedAt=$queuedAt)"
}

/**
 * The newest `rev` of a synced setting this device has taken or sent: `conv:<conversation id>` for a
 * chat's mute, pin, archive, block and nickname, `settings` for the account's. A `sync` item with a
 * lower or equal rev is old. Never exported.
 */
@Entity(tableName = "sync_revs", primaryKeys = ["scope"])
data class SyncRevEntity(
    @ColumnInfo(name = "scope")
    val scope: String,

    @ColumnInfo(name = "rev")
    val rev: Long,
)
