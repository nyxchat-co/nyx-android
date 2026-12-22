package com.nyx.nyxchat.data.ratchet

import com.nyx.nyxchat.domain.model.PeerBundle
import java.util.concurrent.atomic.AtomicInteger

/**
 * A [RatchetCrypto] for host JVM tests, which cannot load the native engine. It models what the
 * service depends on, not the cryptography: an account holds the one-time keys it has handed out,
 * a pre-key message names its session, one-time key and identity key, and a session refuses a
 * sequence number it has taken (`DUPLICATE`), one far ahead of what it has seen (`GAP`) and a
 * message of another session (`BAD_MAC`). Blobs are text, so a test reads them.
 *
 * A blob is sealed under [pickleKey] the way the engine's pickles are: a blob made under another
 * key does not open (`BAD_PICKLE`), which is what a pickle restored onto a device with its own key
 * meets.
 */
class FakeRatchetCrypto(private val name: String, private val pickleKey: String = "") : RatchetCrypto {

    val decryptCalls = AtomicInteger()
    private val counter = AtomicInteger()

    /** Thrown by [startOutbound] while set, as an engine that refuses a bundle does. */
    @Volatile
    var failStartOutbound: Exception? = null

    override fun newAccount(): ByteArray = sealed("A|$name-${counter.incrementAndGet()}|".toByteArray())

    override fun bundle(account: ByteArray): RatchetBundleBlobs {
        val (id, otks) = parseAccount(account)
        val otk = key("otk-$id-${counter.incrementAndGet()}")
        val next = sealed("A|$id|${(otks + otk.hex()).joinToString(",")}".toByteArray())
        return RatchetBundleBlobs(next, key("ik-$id"), otk, kemFor(otk), capsFor(otk))
    }

    override fun startOutbound(account: ByteArray, peerIk: ByteArray, peerOtk: ByteArray, peerKem: ByteArray, peerCaps: Int): ByteArray {
        failStartOutbound?.let { throw it }
        // The session binds the peer's own kem and capability byte, as the engine does: a caller that passes others is refused
        if (!peerKem.contentEquals(kemFor(peerOtk)) || peerCaps != capsFor(peerOtk)) throw RatchetCryptoException(RatchetFailure.MALFORMED)
        val (id, _) = parseAccount(account)
        val sid = "$name-s${counter.incrementAndGet()}"
        return sealed(Session(sid, key("ik-$id").hex(), peerIk.hex(), peerOtk.hex(), acked = false, next = 0, seen = emptySet()).encode())
    }

    override fun acceptInbound(account: ByteArray, pinnedPeerIk: ByteArray?, ct: ByteArray): RatchetInboundBlobs {
        val (id, otks) = parseAccount(account)
        val parts = String(ct).split("|", limit = 6)
        if (parts.size < 6 || parts[0] != "PK") throw RatchetCryptoException(RatchetFailure.MALFORMED)
        val (sid, theirIk, otk, seq) = parts.subList(1, 5)
        val body = parts[5].toByteArray()
        if (otk !in otks) throw RatchetCryptoException(RatchetFailure.MISSING_ONE_TIME_KEY)
        if (pinnedPeerIk != null && pinnedPeerIk.hex() != theirIk) throw RatchetCryptoException(RatchetFailure.MISMATCHED_IDENTITY_KEY)
        val session = Session(sid, key("ik-$id").hex(), theirIk, otk, acked = true, next = 0, seen = setOf(seq.toInt()))
        val account2 = sealed("A|$id|${(otks - otk).joinToString(",")}".toByteArray())
        return RatchetInboundBlobs(account2, sealed(session.encode()), unhex(theirIk), body)
    }

    override fun encrypt(session: ByteArray, plaintext: ByteArray): RatchetEncryptedBlobs {
        val s = Session.decode(open(session))
        val seq = s.next
        val ct = if (s.acked) "MSG|${s.sid}|$seq|" else "PK|${s.sid}|${s.ourIk}|${s.otk}|$seq|"
        return RatchetEncryptedBlobs(sealed(s.copy(next = seq + 1).encode()), ct.toByteArray() + plaintext)
    }

    override fun decrypt(session: ByteArray, ct: ByteArray): RatchetDecryptedBlobs {
        decryptCalls.incrementAndGet()
        val s = Session.decode(open(session))
        val parts = String(ct).split("|", limit = if (String(ct).startsWith("PK|")) 6 else 4)
        if (parts.size < (if (parts[0] == "PK") 6 else 4)) throw RatchetCryptoException(RatchetFailure.MALFORMED)
        val (sid, seq, body) = if (parts[0] == "PK") Triple(parts[1], parts[4], parts[5]) else Triple(parts[1], parts[2], parts[3])
        if (sid != s.sid) throw RatchetCryptoException(RatchetFailure.BAD_MAC)
        val n = seq.toInt()
        if (n in s.seen) throw RatchetCryptoException(RatchetFailure.DUPLICATE)
        if (n > (s.seen.maxOrNull() ?: -1) + MAX_GAP) throw RatchetCryptoException(RatchetFailure.GAP)
        return RatchetDecryptedBlobs(sealed(s.copy(acked = true, seen = s.seen + n).encode()), body.toByteArray())
    }

    override fun sessionId(session: ByteArray): String = open(session).let { Session.decode(it).sid }

    override fun isPreKey(ct: ByteArray): Boolean = String(ct).startsWith("PK|")

    override fun preKeySessionId(ct: ByteArray): String = String(ct).split("|")[1]

    override fun preKeyOneTimeKey(ct: ByteArray): ByteArray {
        val parts = String(ct).split("|", limit = 6)
        if (parts.size < 6 || parts[0] != "PK") throw RatchetCryptoException(RatchetFailure.MALFORMED)
        return unhex(parts[3])
    }

    private data class Session(val sid: String, val ourIk: String, val peerIk: String, val otk: String, val acked: Boolean, val next: Int, val seen: Set<Int>) {
        fun encode(): ByteArray = "S|$sid|$ourIk|$peerIk|$otk|$acked|$next|${seen.joinToString(",")}".toByteArray()

        companion object {
            fun decode(blob: ByteArray): Session {
                val p = String(blob).split("|", limit = 8)
                return Session(p[1], p[2], p[3], p[4], p[5].toBoolean(), p[6].toInt(), p[7].split(",").filter { it.isNotEmpty() }.map { it.toInt() }.toSet())
            }
        }
    }

    private fun sealed(blob: ByteArray): ByteArray = "$pickleKey#".toByteArray() + blob

    /** The plain blob inside [blob], or `BAD_PICKLE` when it was sealed under another key. */
    private fun open(blob: ByteArray): ByteArray {
        val prefix = "$pickleKey#".toByteArray()
        if (blob.size < prefix.size || !blob.copyOfRange(0, prefix.size).contentEquals(prefix)) throw RatchetCryptoException(RatchetFailure.BAD_PICKLE)
        return blob.copyOfRange(prefix.size, blob.size)
    }

    private fun parseAccount(sealedAccount: ByteArray): Pair<String, List<String>> {
        val account = open(sealedAccount)
        val p = String(account).split("|", limit = 3)
        return p[1] to p[2].split(",").filter { it.isNotEmpty() }
    }

    private fun key(seed: String): ByteArray = ByteArray(32) { i -> (seed.hashCode() + i * 31 + seed.length).toByte() }

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

    private fun unhex(text: String): ByteArray = ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private operator fun <T> List<T>.component4(): T = this[3]

    companion object {
        private const val MAX_GAP = 1000

        /** The ML-KEM key a bundle with one-time key [otk] publishes: 1184 bytes that differ per key. */
        fun kemFor(otk: ByteArray): ByteArray = ByteArray(PeerBundle.KEM_BYTES) { i -> (otk[i % otk.size] + i).toByte() }

        /** The capability byte a bundle with one-time key [otk] publishes: never 0, and differs per key. */
        fun capsFor(otk: ByteArray): Int = (0xA5 xor otk[0].toInt()) and 0xFF
    }
}
