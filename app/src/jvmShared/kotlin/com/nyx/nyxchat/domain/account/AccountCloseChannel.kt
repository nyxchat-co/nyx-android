package com.nyx.nyxchat.domain.account

/** What the account delete needs from the main mediator socket. */
interface AccountCloseChannel {
    /** Brings the main socket up and waits for it to authenticate; false when it does not in time. */
    suspend fun connect(): Boolean

    /** Sends one `account-close` page and waits for the mediator's ACK; false for a NACK, a timeout or no connection. */
    suspend fun sendPage(dids: List<String>, last: Boolean): Boolean

    /**
     * Marks that the mediator ends this connection after the `last` page, so no reconnect and no
     * readvertise pass follows and rebuilds the account. `false` takes the mark back when the page
     * failed, and redials.
     */
    fun expectClose(expected: Boolean)

    /**
     * Stops every advertise on this phone while the delete runs, so none binds a DID again after
     * its page was ACKed; `false` lets them go on again, for a delete that failed.
     */
    fun stopAdvertising(stopped: Boolean)
}
