package com.nyx.nyxchat.domain.devices

/** The link this main device has under way, as the disk has it. [sent] once the whole snapshot is queued. */
class PendingLink(val ownDeviceId: String, val atMaximum: Boolean, val sent: Boolean) {
    override fun toString() = "PendingLink(sent=$sent)"
}

/** The mark of a link that has not settled, so that the next process ends what this one began instead of listing a device that never joined. */
interface PendingLinkStore {

    fun get(): PendingLink?

    /** False when it did not reach the disk. */
    fun put(link: PendingLink): Boolean

    fun clear()
}
