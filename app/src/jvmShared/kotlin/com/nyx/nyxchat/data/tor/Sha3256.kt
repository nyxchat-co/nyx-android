package com.nyx.nyxchat.data.tor

/**
 * SHA3-256 (FIPS 202) in plain Kotlin. Android's JCA has no SHA-3 digest (Conscrypt registers
 * MD5 and SHA-1/2 only, and the platform BouncyCastle leaves SHA-3 out), and the onion address
 * checksum [OnionHosts] checks is SHA3-256, so the digest comes from here and not from
 * `MessageDigest`. It hashes short inputs once; it is not a streaming API.
 */
internal object Sha3256 {
    private const val RATE_BYTES = 136
    private const val DIGEST_BYTES = 32
    private const val LANES = 25
    private const val ROUNDS = 24

    private val ROUND_CONSTANTS = ulongArrayOf(
        0x0000000000000001uL, 0x0000000000008082uL,
        0x800000000000808AuL, 0x8000000080008000uL,
        0x000000000000808BuL, 0x0000000080000001uL,
        0x8000000080008081uL, 0x8000000000008009uL,
        0x000000000000008AuL, 0x0000000000000088uL,
        0x0000000080008009uL, 0x000000008000000AuL,
        0x000000008000808BuL, 0x800000000000008BuL,
        0x8000000000008089uL, 0x8000000000008003uL,
        0x8000000000008002uL, 0x8000000000000080uL,
        0x000000000000800AuL, 0x800000008000000AuL,
        0x8000000080008081uL, 0x8000000000008080uL,
        0x0000000080000001uL, 0x8000000080008008uL,
    ).map { it.toLong() }.toLongArray()

    private val ROTATIONS = intArrayOf(
        1, 3, 6, 10, 15, 21, 28, 36, 45, 55, 2, 14, 27, 41, 56, 8, 25, 43, 62, 18, 39, 61, 20, 44,
    )

    private val PI_LANES = intArrayOf(
        10, 7, 11, 17, 18, 3, 5, 16, 8, 21, 24, 4, 15, 23, 19, 13, 12, 2, 20, 14, 22, 9, 6, 1,
    )

    fun digest(input: ByteArray): ByteArray {
        val state = LongArray(LANES)
        val padded = pad(input)
        for (offset in padded.indices step RATE_BYTES) {
            for (lane in 0 until RATE_BYTES / 8) {
                var word = 0L
                for (byte in 7 downTo 0) {
                    word = (word shl 8) or (padded[offset + lane * 8 + byte].toLong() and 0xFF)
                }
                state[lane] = state[lane] xor word
            }
            permute(state)
        }
        val out = ByteArray(DIGEST_BYTES)
        for (index in out.indices) {
            out[index] = (state[index / 8] ushr (8 * (index % 8))).toByte()
        }
        return out
    }

    /** The message, the SHA-3 domain bits `01` and pad10*1, up to a multiple of the rate. */
    private fun pad(input: ByteArray): ByteArray {
        val blocks = input.size / RATE_BYTES + 1
        val padded = ByteArray(blocks * RATE_BYTES)
        input.copyInto(padded)
        padded[input.size] = (padded[input.size].toInt() or 0x06).toByte()
        padded[padded.size - 1] = (padded[padded.size - 1].toInt() or 0x80).toByte()
        return padded
    }

    private fun rotl(value: Long, bits: Int): Long = (value shl bits) or (value ushr (64 - bits))

    private fun permute(a: LongArray) {
        val c = LongArray(5)
        for (round in 0 until ROUNDS) {
            // theta
            for (x in 0 until 5) c[x] = a[x] xor a[x + 5] xor a[x + 10] xor a[x + 15] xor a[x + 20]
            for (x in 0 until 5) {
                val d = c[(x + 4) % 5] xor rotl(c[(x + 1) % 5], 1)
                for (y in 0 until LANES step 5) a[y + x] = a[y + x] xor d
            }
            // rho and pi
            var carried = a[1]
            for (step in 0 until ROUNDS) {
                val target = PI_LANES[step]
                val next = a[target]
                a[target] = rotl(carried, ROTATIONS[step])
                carried = next
            }
            // chi
            for (y in 0 until LANES step 5) {
                for (x in 0 until 5) c[x] = a[y + x]
                for (x in 0 until 5) a[y + x] = c[x] xor (c[(x + 1) % 5].inv() and c[(x + 2) % 5])
            }
            // iota
            a[0] = a[0] xor ROUND_CONSTANTS[round]
        }
    }
}
