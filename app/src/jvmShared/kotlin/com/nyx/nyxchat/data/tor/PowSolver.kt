package com.nyx.nyxchat.data.tor

/**
 * The proof of work of a whistle account's AUTH on the onion listener (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"):
 * the smallest counter `n` for which `SHA-256("nyx-pow-1" || nonce || did || n_le64)` has at least
 * `bits` leading zero bits. The one implementation, [UniffiPowSolver], runs navia-tor's solver, so
 * the rest of the app, and its tests, never load the library.
 */
interface PowSolver {
    /**
     * The counter for [nonce] (the 16 raw bytes of the hello's challenge) and [did] at [bits].
     * Cancelling the caller stops the search.
     *
     * @throws TorEngineException when the arguments are refused (`invalid_pow_argument`), the
     *   search is cancelled natively (`pow_cancelled`) or fails to start
     */
    suspend fun solve(nonce: ByteArray, did: String, bits: Int): Long
}
