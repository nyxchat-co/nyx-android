package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether the attachments of the note to self leave this device. They are kept here while the account has no other device: with one,
 * a note's attachments are uploaded like a chat's and their descriptor goes to the other devices through `sync`. At Maximum they stay
 * even then: the blob lane is the main account's, the note is no chat's mailbox, and both devices fetching one blob under their own
 * accounts would tie the two accounts together for the mediator. The note's text still syncs over the link pair.
 */
fun interface LinkedAccount {
    suspend fun sharesNoteAttachments(): Boolean

    /** Whether this device is a linked one, whose chats keep the main device's DIDs. */
    suspend fun isLinkedDevice(): Boolean = false
}

/** An account of one device: the transfer layer of a test that has no linked device. */
internal object NoLinkedAccount : LinkedAccount {
    override suspend fun sharesNoteAttachments(): Boolean = false
}

@Singleton
class RoomLinkedAccount @Inject constructor(
    private val dao: DeviceDao,
    private val maximum: MaxAnonymityMode,
) : LinkedAccount {
    override suspend fun sharesNoteAttachments(): Boolean = !maximum.isOn() && dao.ownDevices().isNotEmpty()

    override suspend fun isLinkedDevice(): Boolean = !dao.isMain()
}
