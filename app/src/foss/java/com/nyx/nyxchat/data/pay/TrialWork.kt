package com.nyx.nyxchat.data.pay

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.security.MessageDigest

/** The digest of one nonce for one hash; the search and its tests both go through it. */
internal class TrialSearch(h: String) {
    private val sha = MessageDigest.getInstance("SHA-256")
    private val prefix = "${TrialWork.DOMAIN}$h".toByteArray(Charsets.US_ASCII)

    fun digest(nonce: Long): ByteArray {
        sha.update(prefix)
        return sha.digest(nonce.toString().toByteArray(Charsets.US_ASCII))
    }
}

/**
 * The work the issuer asks for before it keeps the hash of a free month's code: SHA-256 over the domain word,
 * the hash and the nonce in decimal must start with [bits] zero bits. It slows a script down, nothing more.
 */
object TrialWork {
    internal const val DOMAIN = "nyx-trial-pow/1"
    private const val CHECK_EVERY = 0xFFFL

    fun holds(digest: ByteArray, bits: Int): Boolean {
        var zeros = 0
        for (byte in digest) {
            val value = byte.toInt() and 0xFF
            if (value == 0) {
                zeros += 8
            } else {
                zeros += Integer.numberOfLeadingZeros(value) - 24
                break
            }
        }
        return zeros >= bits
    }

    /** The first nonce from zero up that meets [bits]; it stops when the coroutine is cancelled. */
    suspend fun solve(h: String, bits: Int): Long {
        val search = TrialSearch(h)
        var nonce = 0L
        while (true) {
            if (nonce and CHECK_EVERY == 0L) currentCoroutineContext().ensureActive()
            if (holds(search.digest(nonce), bits)) return nonce
            nonce++
        }
    }
}
