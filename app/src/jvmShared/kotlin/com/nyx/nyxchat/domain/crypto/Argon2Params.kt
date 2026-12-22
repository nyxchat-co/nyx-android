package com.nyx.nyxchat.domain.crypto

/**
 * The Argon2id cost of a backup key: memory in KiB, passes, and lanes.
 *
 * Stored in the archive header, so a reader derives with the cost the writer chose.
 */
data class Argon2Params(
    val memoryKib: Int,
    val iterations: Int,
    val parallelism: Int,
)
