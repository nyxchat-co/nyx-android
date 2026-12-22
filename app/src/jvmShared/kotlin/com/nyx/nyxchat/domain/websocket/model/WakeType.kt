package com.nyx.nyxchat.domain.websocket.model

/**
 * A value of the advertise member `wake` (`docs/protocols/push.md`, "Advertise attributes and hints"): a wake type the advertised
 * DID accepts. It needs `push/1` on the connection.
 *
 * `ring` is the other value: a call offer may wake the device (`docs/protocols/calls.md`, "Mediator control plane"). It goes out only
 * with `call: true`.
 *
 * @property wire the wake type as the advertise spells it
 */
enum class WakeType(val wire: String) {
    /** A message for the DID may wake the device. */
    MESSAGE("message"),

    /** A call offer for the DID may wake the device. Only beside `call: true` (`docs/protocols/calls.md`, "Mediator control plane"). */
    RING("ring"),
}
