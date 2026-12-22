package com.nyx.nyxchat.domain.model

import org.json.JSONObject

/**
 * The size an inbound message's body had on the wire.
 *
 * A body limit has to be measured on the text the Navia FFI hands over (`DIDCommMessage.body`),
 * serde_json's compact form with every number as the sender wrote it, before anything parses it.
 * `org.json` reads an integer beyond `Long`, and every number with a fraction or an exponent, as a
 * `Double` and writes it back in its own form, so no length measured from the parsed body, or from
 * text rendered from it, can stand in (`docs/protocols/attachments.md`, "On the device"). The inbound pipeline measures that
 * text and writes the UTF-8 byte count into the handler document under [FIELD_BODY_BYTES]. Only the
 * document of a message that unpacked carries it: a raw frame that claims it has it removed.
 */
object InboundBodySize {

    /** Top-level field of the handler document that carries the body's UTF-8 length on the wire. */
    const val FIELD_BODY_BYTES = "body_bytes"

    /**
     * The body size the inbound pipeline wrote into [message], or null when it carries none or a
     * value that is not a JSON integer from 0 to `Int.MAX_VALUE`.
     */
    fun of(message: JSONObject): Int? = when (val value = message.opt(FIELD_BODY_BYTES)) {
        is Int -> value.takeIf { it >= 0 }
        is Long -> value.takeIf { it in 0..Int.MAX_VALUE }?.toInt()
        else -> null
    }
}
