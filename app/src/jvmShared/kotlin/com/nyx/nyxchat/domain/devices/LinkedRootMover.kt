package com.nyx.nyxchat.domain.devices

/** What a linked device files when the main device moves a root to a new DID (protocol 7.6, `did-rebind`): the devices, the chat and the lists follow the new root. */
fun interface LinkedRootMover {
    suspend fun move(old: String, new: String)
}
