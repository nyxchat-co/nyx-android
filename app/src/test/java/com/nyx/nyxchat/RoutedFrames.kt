package com.nyx.nyxchat

import com.nyx.nyxchat.domain.model.RoutedFrame

/**
 * A [RoutedFrame] for a test: [frame] on the wire and, unless a test names one, the forward id
 * derived from it, so the same frame always equals itself.
 */
fun routed(frame: String, ackId: String = "ack:$frame"): RoutedFrame = RoutedFrame(frame, ackId)

/**
 * What Navia's `unpack` returns for a frame whose sender it proved: [from] is that sender, and the
 * time fields are set and current.
 */
fun unpackedOf(
    id: String,
    msgType: String,
    body: String = "{}",
    from: String = "did:peer:2.EzPeerDid",
    to: List<String> = listOf("did:peer:2.EzOwnDid"),
): uniffi.navia_core.UnpackedMessage = uniffi.navia_core.UnpackedMessage(
    id = id,
    msgType = msgType,
    body = body,
    from = from,
    to = to,
    createdTime = 1_700_000_000uL,
    expiresTime = 4_000_000_000uL,
    channel = uniffi.navia_core.Channel.BARE,
)
