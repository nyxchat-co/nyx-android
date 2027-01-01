package com.nyx.nyxchat.domain.devices

/**
 * The closing of a DID (protocol 5.15): its own signed statement that it is closed for ever. A linked device signs one for every
 * DID it has and gives it to the main device, which presents them to the mediator when it removes the device.
 */
interface Closer {

    /** The closing of [did], a DID of ours, signed with its key; null when it could not be made. Throws while the store is closed. */
    suspend fun sign(did: String): ByteArray?

    /** The DID that [closing] closes; null when it is no closing or its signature does not verify. Throws while the store is closed. */
    suspend fun owner(closing: ByteArray): String?
}

/** What the mediator answers the AUTH of a closed DID with: its closing (protocol 5.2). */
fun interface ClosedRefusal {

    /** The mediator refused the AUTH of [did], which this device had just sent, with [closing]. */
    suspend fun take(did: String, closing: ByteArray)

    companion object {
        val None = ClosedRefusal { _, _ -> }
    }
}
