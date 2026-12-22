package com.nyx.nyxchat.data.navia

import com.nyx.nyxchat.domain.model.MessageText

/**
 * The limits the app's outgoing DIDComm plaintext keeps to (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle").
 *
 * Message ids follow the protocol rule of 1–128 printable ASCII characters, which lives in the domain as
 * [com.nyx.nyxchat.domain.model.MessageId] so the inbound handlers can apply it too. Every id the
 * app mints is a UUID v4 string, which sits inside that rule (`WireLimitsTest` pins it), and
 * `InboundPipeline.dispatch` holds every inbound id to it before anything is keyed on the id.
 */
internal object WireLimits {

    /**
     * The longest frame the mediator's onion listener takes from a whistle account: 256 KiB of UTF-8,
     * against the 4 MiB of the clearnet socket. A frame over it is refused before it is written.
     *
     * The largest whistle frame, a text of 16 000 four-byte characters through the ratchet and the
     * padding to the size ladder, measures 242 108 B (the mediator's `frame_budget` test;
     * navia's `frame_sizes` test measured 241 645 B), so it fits with 20 036 B spare and the limit stays.
     * `WireLimitsTest` pins it: the mediator's default is the same 256 KiB, and the two rise together.
     */
    const val ONION_MAX_FRAME_BYTES = 256 * 1024

    /**
     * [text] with every U+0000 removed and every other character kept exactly as written.
     *
     * The organisation gateway stores text as Postgres `TEXT`, which holds every code point except
     * U+0000. It ACKs and drops, with no receipt, a `whistle-open` or a basic message whose text
     * carries one, and applies a close whose note carries one without the note. U+0000
     * shows nothing a reader could see, so removing it before packing is what lets the message
     * arrive at all. The text the organisation gateway stores — `whistle-open` text and
     * basic-message bodies — goes through here.
     *
     * The rule itself is [MessageText.withoutNul], the one definition the composers also measure a
     * draft with, so what they count is exactly what leaves here. Returns [text] itself when it
     * holds no U+0000.
     */
    fun withoutNul(text: String): String = MessageText.withoutNul(text)
}
