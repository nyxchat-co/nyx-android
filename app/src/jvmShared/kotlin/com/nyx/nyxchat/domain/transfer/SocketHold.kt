package com.nyx.nyxchat.domain.transfer

/**
 * Takes the mediator socket down and keeps it down while the old phone streams its archive, so no
 * message arrives on a phone that is about to be erased after the archive was cut: the mediator
 * keeps it queued for the new phone. Push wakes and redials cannot revive a held socket.
 */
interface SocketHold {
    /** Disconnects, lets a message in hand finish, and keeps the socket down until [release]. */
    suspend fun holdDown()

    /** Lifts the hold and, when [reconnect], dials again: the transfer failed and this phone stays. */
    fun release(reconnect: Boolean)
}
