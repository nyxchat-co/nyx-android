package com.nyx.nyxchat.domain.model

import org.json.JSONObject

/**
 * When the mediator accepted an inbound message from its sender.
 *
 * A message that waited in the mediator's queue while this device was offline would otherwise show
 * the time it was fetched, not the time it was sent. The mediator's delivery frame carries
 * `received_at`, unix milliseconds, next to `delivery_id` and `json`; the inbound pipeline reads it
 * from a frame that has a `json` member, never from one without (that frame is the sender's own
 * payload), and writes it into the handler document under [FIELD_RECEIVED_AT]. Only the document of a message that
 * unpacked carries it: a raw frame that claims it has it removed, like the sender proof. An older
 * mediator sends none, and the message is then stamped with the time it arrived.
 *
 * A message the sender sent again, after the pair's sessions were reset (a resend of history) or
 * from its outbox (a replay of a message written offline or that failed), carries the time it was
 * written under [FIELD_SENT_AT], inside the sealed inner message, and is stamped with that instead,
 * so it sits where it was written and not at the time of the resend.
 */
object InboundReceivedAt {

    /** Top-level field of the handler document, and of the mediator's delivery frame. */
    const val FIELD_RECEIVED_AT = "received_at"

    /** Top-level field of the handler document: when the sender wrote the message, set on a resend or a replay only. */
    const val FIELD_SENT_AT = "sent_at"

    /** 2020-01-01: the app did not exist before it, so an earlier value is garbage. */
    private const val EARLIEST_MS = 1_577_836_800_000L

    /** 2100-01-01: far past any clock, so a later value is garbage rather than a far-future time. */
    private const val LATEST_MS = 4_102_444_800_000L

    /**
     * [value] as a time, or null when it is not a JSON integer within a sane range. A number with
     * a fraction or an exponent, a string and a boolean all read as absent.
     */
    fun parse(value: Any?): Long? {
        val millis = when (value) {
            is Int -> value.toLong()
            is Long -> value
            else -> return null
        }
        return millis.takeIf { it in EARLIEST_MS..LATEST_MS }
    }

    /** The time the pipeline wrote into [message], or null when it carries none or an unusable one. */
    fun of(message: JSONObject): Long? = parse(message.opt(FIELD_RECEIVED_AT))

    /**
     * The timestamp a stored inbound message gets: the mediator's time, never later than [now]
     * (a mediator clock ahead of ours must not put a message in the future), and [now] when there
     * is no usable one. A resend or a replay gets the time it was written instead, but never later
     * than that and never further back than a resend reaches
     * ([com.nyx.nyxchat.constants.AppConstants.Ratchet.RESEND_MAX_AGE_MS]): the sender names it,
     * so it cannot be trusted to put a message anywhere it likes.
     */
    fun timestampOf(message: JSONObject, now: Long): Long {
        val received = minOf(of(message) ?: now, now)
        val sent = parse(message.opt(FIELD_SENT_AT)) ?: return received
        return sent.coerceIn(received - com.nyx.nyxchat.constants.AppConstants.Ratchet.RESEND_MAX_AGE_MS, received)
    }
}
