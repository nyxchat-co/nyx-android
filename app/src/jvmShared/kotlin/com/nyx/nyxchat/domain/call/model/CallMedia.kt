package com.nyx.nyxchat.domain.call.model

/**
 * The media of a call (`docs/protocols/calls.md`, "The call protocol `navia-call/1.0`" `media`). Audio is always part of a call, so the wire
 * lists `["audio"]` or `["audio", "video"]`; the same two values are the `calls.media` column of
 * the call log.
 */
enum class CallMedia {
    /** `["audio"]`. */
    AUDIO,

    /** `["audio", "video"]`. */
    VIDEO,

    ;

    /**
     * This media, without video unless [other] has it too: what an answer may send when the
     * offer asked for [other] (the calls protocol, an answer "may drop video", the glare loser answers
     * with only what its own user chose).
     */
    fun coerceAtMost(other: CallMedia): CallMedia = if (this == VIDEO && other == VIDEO) VIDEO else AUDIO
}
