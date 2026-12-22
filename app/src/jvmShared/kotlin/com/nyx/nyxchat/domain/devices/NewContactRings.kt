package com.nyx.nyxchat.domain.devices

/**
 * A direct chat has just become ACTIVE on this device. The main device gives its linked devices the ring tokens of the new
 * contact's devices, so they can call it (protocol 7.7, `ring`); any other device does nothing.
 */
fun interface NewContactRings {

    suspend fun contactActive(conversationId: String)

    companion object {
        val None = NewContactRings { }
    }
}
