package com.nyx.nyxchat.utils

/**
 * Syntax check for `did:peer:2` strings that arrive from the network (`docs/protocols/whistles.md`, "Handshake messages").
 *
 * A `did:peer:2` is a list of dot-separated, purpose-prefixed elements. The key elements (`V`
 * authentication, `E` key agreement, `A` assertion) are `z` plus a base58btc multikey; the service
 * element (`S`) is base64url of an abbreviated service document and carries no `z`. A DID with no
 * key-agreement (`E`) element cannot receive encrypted messages, so it is not accepted either.
 */
object PeerDid {

    /** The longest DID the gateway and the receipt holder take. */
    const val MAX_CHARS = 2_048

    private val GRAMMAR = Regex("^did:peer:2(\\.(?:[VEA]z[1-9A-HJ-NP-Za-km-z]+|S[A-Za-z0-9_-]+))+$")

    fun isWellFormed(did: String): Boolean = did.length <= MAX_CHARS && GRAMMAR.matches(did) && did.contains(".Ez")
}
