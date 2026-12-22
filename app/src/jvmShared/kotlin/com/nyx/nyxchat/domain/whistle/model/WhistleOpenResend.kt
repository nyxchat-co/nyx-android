package com.nyx.nyxchat.domain.whistle.model

/**
 * What a source's tap on "resend" did to a whistle whose open was not delivered
 * ([com.nyx.nyxchat.domain.whistle.repository.WhistleRepository.resendOpen]).
 */
enum class WhistleOpenResend {
    /** The conversation has no open to send again: the resend is an ordinary one. */
    NOT_AN_OPEN,

    /** The open is queued for the whistle's link; its messages wait for the accept again. */
    SENT,

    /** Too soon after the last send: nothing changed, and the queued messages are still marked as not delivered. */
    NOT_SENT,
}
