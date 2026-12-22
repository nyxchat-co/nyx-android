package com.nyx.nyxchat.data.attachments.decode

/** Why an image did not decode. The UI shows every one of them as "Couldn't be opened". */
enum class DecodeFailure {
    /** Not the JPEG or PNG it was sent as, animated, or a thumbnail that is not JPEG. */
    REFUSED_FORMAT,

    /** More encoded bytes than its kind allows. */
    REFUSED_SIZE,

    /** A header naming more than 16 384 px on a side or 50 MP, or more than 128 px for a thumbnail. */
    REFUSED_DIMENSIONS,

    /** The platform decoder could not decode the bytes. */
    UNDECODABLE,

    /** A target outside 1..16 384 px per side or over 50 MP. */
    BAD_REQUEST,

    /** A reply that broke the protocol: its magic, its status, or pixels the request did not ask for. */
    BAD_REPLY,

    /** The decoder's process died, or closed its pipe before the reply was whole. */
    SERVICE_DIED,

    /** No whole reply within the decoder's timeout. */
    TIMEOUT,

    /** The service could not be bound. */
    UNAVAILABLE,
}
