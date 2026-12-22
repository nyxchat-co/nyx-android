package com.nyx.nyxchat.domain.call.model

/**
 * The body of an `ice-servers` reply (`docs/protocols/calls.md`, "Mediator control plane"), after the client's URL filter: only
 * `turn:` and `turns:` URLs, relay policy whatever the reply said.
 *
 * Credentials live in memory for the life of one call and are released when it ends. [toString]
 * leaves out every username and credential.
 */
data class IceServersGrant(
    val servers: List<IceServer>,
    /** The credential lifetime the mediator granted, in seconds. */
    val ttlSeconds: Long,
) {
    /** Every username the grant minted: each one is released when the call no longer needs it. */
    val usernames: List<String> get() = servers.map { it.username }.distinct()

    override fun toString(): String = "IceServersGrant(servers=${servers.size}, ttlSeconds=$ttlSeconds)"
}

/** One entry of `ice_servers`. */
data class IceServer(
    val urls: List<String>,
    val username: String,
    val credential: String,
) {
    override fun toString(): String = "IceServer(urls=${urls.size})"
}
