package com.nyx.nyxchat.domain.websocket.model

/**
 * The mediator refused a frame with a NACK ([AckResult.Nacked]). A subtype of
 * [IllegalStateException], like every other send that did not reach the mediator's queue, so a
 * caller that treats those alike treats this one so too; a caller that holds a send for
 * [NackCode.UPDATE_REQUIRED] or [NackCode.RATE_LIMITED] reads [code] and [retryAfterSeconds].
 *
 * The message names the code only.
 *
 * @property code why the mediator refused the frame
 * @property retryAfterSeconds `retry_after_s` of the NACK, when it carried one
 */
class MediatorNackedException(
    val code: NackCode,
    val retryAfterSeconds: Long?,
) : IllegalStateException("The mediator refused the frame: ${code.wire}")
