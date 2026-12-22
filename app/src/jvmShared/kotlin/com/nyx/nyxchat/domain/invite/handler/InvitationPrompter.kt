package com.nyx.nyxchat.domain.invite.handler

/**
 * How [IncomingInvitationHandler] reaches the person holding the phone. The handler decides what
 * happened to an invitation; the UI layer decides how that looks. `GlobalModalManager` implements
 * it, bound in `di/GlobalModalModule`. A solicited INVITE needs no call here: the handler stores
 * it, and the accept modal reads it from the pending invitations after the PIN.
 */
interface InvitationPrompter {
    /** A connection this device asked for has just gone ACTIVE on the other side. */
    fun announceConnectionActive()
}
