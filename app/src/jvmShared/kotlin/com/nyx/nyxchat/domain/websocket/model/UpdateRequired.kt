package com.nyx.nyxchat.domain.websocket.model

/**
 * The mediator will not take this build's forwards: the build is older than the `min_client` the
 * mediator holds for its platform (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"). Reading,
 * receiving and ACKing carry on; only sending is refused, until the app is updated or the mediator
 * lowers the value.
 *
 * @property minClient the build the mediator asks for, or null when only a NACK said so and the
 *   session named none
 */
data class UpdateRequired(val minClient: Long?)
