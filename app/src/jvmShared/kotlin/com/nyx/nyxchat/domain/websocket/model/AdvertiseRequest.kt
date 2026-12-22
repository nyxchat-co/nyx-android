package com.nyx.nyxchat.domain.websocket.model

/**
 * Why one of our DIDs is advertised, which tells the advertise writer where its attributes come from
 * (`docs/protocols/push.md`, "Advertise attributes and hints").
 *
 * The writer works the attributes out when it writes the advertise, under the DID's own lock, not
 * when the request was made: two changes of one conversation, or a change and a re-advertise pass
 * that started before it, therefore leave the newer state last.
 *
 * On a connection whose session does not list `push/1`, [Opening] and [Listed] advertise the
 * binding alone, with no attributes, and [Changed] sends nothing.
 */
sealed interface AdvertiseRequest {
    /**
     * A DID coming into use, advertised before the row that will hold it is stored: a new invite,
     * the scanner's PENDING DIRECT DID, a new whistle, a new group DID. It opens as [didClass],
     * accepting a message wake.
     */
    data class Opening(val didClass: DidClass) : AdvertiseRequest

    /**
     * The re-advertise pass, for a DID that [source] listed. The source's own inputs (mute, the
     * conversation's state) are read again when the advertise is written; a DID the source no longer
     * holds by then is skipped, since the change that removed it sent its own advertise.
     */
    data class Listed(val source: ReceiveDidSource) : AdvertiseRequest

    /**
     * A change to the conversation the DID belongs to: mute or unmute, a conversation turning
     * ACTIVE, a delete, a close, an invite expired or deleted, or a PENDING DIRECT row removed or
     * aged out (the re-advertise pass sends that one). The DID is advertised as the app stores it
     * when the advertise is written, and with the closing advertise ([AdvertiseAttrs.CLOSING]) when
     * nothing receives on it any more.
     */
    data object Changed : AdvertiseRequest

    /**
     * A link DID of ours, the one half of the pair two devices of one account talk over ([AdvertiseAttrs.LINK]):
     * class `chat`, `wake: []` and not callable. Nothing wakes a device for what another device of the same person says.
     */
    data object Link : AdvertiseRequest
}

/**
 * Where the re-advertise pass found a DID (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"). A DID found in more than one
 * source counts for the first of them: an invite wins (`docs/protocols/push.md`, "Advertise attributes and hints"). A whistle
 * account is in no source: it is never advertised ([com.nyx.nyxchat.data.whistle.WhistleWire]).
 */
enum class ReceiveDidSource {
    /** The DID of an invite this device offered that is still pending: class `connection`. */
    INVITE,

    /** Our DID on a DIRECT conversation that can still receive, or our group DID. */
    CONVERSATION,
}
