package com.nyx.nyxchat.data.ratchet

import com.nyx.nyxchat.domain.auth.KeyGate
import uniffi.navia_core.RatchetEngine
import uniffi.navia_core.RatchetException
import uniffi.navia_core.ratchetIsPreKey
import uniffi.navia_core.ratchetPreKeyOneTimeKey
import uniffi.navia_core.ratchetPreKeySessionId
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Why a [RatchetCrypto] call failed, the variants of Navia's `RatchetError` the app tells apart
 * (`navia-ratchet/README.md`, "Errors").
 */
enum class RatchetFailure {
    /** The message key was used before, or was discarded. Not proof against the session. */
    DUPLICATE,

    /** More than 2000 messages ahead of the session's chain. Not proof against the session. */
    GAP,

    /** The MAC does not verify. Not proof against the session. */
    BAD_MAC,

    /** A pre-key message names a one-time key the account does not hold; also what a replay gives. */
    MISSING_ONE_TIME_KEY,

    /** The identity key of a pre-key message differs from the pinned one. */
    MISMATCHED_IDENTITY_KEY,

    /** A low-order point. Deterministic: drop the input. */
    NON_CONTRIBUTORY_KEY,

    /** Not what its type says: a bad envelope, an undecodable message or bad padding. Deterministic. */
    MALFORMED,

    /** A blob does not open under the pickle key: a local fault, not the peer's. */
    BAD_PICKLE,

    /** Something that should not happen, or a key argument of the wrong length. */
    INTERNAL,
}

/** A failed [RatchetCrypto] call; the message is the stable code only, never key material or content. */
class RatchetCryptoException(val failure: RatchetFailure) : Exception(failure.name.lowercase()) {
    /** Whether the engine refused the peer's bundle itself: the same bundle is refused again, so a caller drops it. */
    fun refusesBundle(): Boolean = failure == RatchetFailure.MALFORMED || failure == RatchetFailure.NON_CONTRIBUTORY_KEY
}

/** An account after `bundle`: the identity key, the fresh one-time key and its paired ML-KEM key to publish, with the capability byte. */
class RatchetBundleBlobs(val account: ByteArray, val ik: ByteArray, val otk: ByteArray, val kem: ByteArray, val caps: Int) {
    override fun toString(): String = "RatchetBundleBlobs(account=${account.size} bytes)"
}

/** What `acceptInbound` built from a pre-key message. */
class RatchetInboundBlobs(val account: ByteArray, val session: ByteArray, val peerIk: ByteArray, val plaintext: ByteArray) {
    override fun toString(): String = "RatchetInboundBlobs(session=${session.size} bytes, plaintext=${plaintext.size} bytes)"
}

/** The new session blob and the ciphertext of `encrypt`. */
class RatchetEncryptedBlobs(val session: ByteArray, val ct: ByteArray) {
    override fun toString(): String = "RatchetEncryptedBlobs(session=${session.size} bytes, ct=${ct.size} bytes)"
}

/** The new session blob and the plaintext of `decrypt`. */
class RatchetDecryptedBlobs(val session: ByteArray, val plaintext: ByteArray) {
    override fun toString(): String = "RatchetDecryptedBlobs(session=${session.size} bytes, plaintext=${plaintext.size} bytes)"
}

/**
 * The blob-in, blob-out surface of Navia's pairwise Olm engine. Every state is an opaque blob
 * sealed under a device-bound key; a call takes the blobs it needs and returns the new ones, and
 * the caller stores each returned blob before it uses it for anything else. A failing call
 * changes nothing. The calls are synchronous and hold no state of their own, so any thread may
 * call them; serialising the calls on one account or session is the caller's job
 * ([RatchetService]).
 *
 * The interface exists so the store logic runs against a fake in a unit test: the native engine
 * does not load on the host JVM.
 *
 * @throws RatchetCryptoException from every call that can fail
 */
interface RatchetCrypto {
    fun newAccount(): ByteArray

    fun bundle(account: ByteArray): RatchetBundleBlobs

    fun startOutbound(account: ByteArray, peerIk: ByteArray, peerOtk: ByteArray, peerKem: ByteArray, peerCaps: Int): ByteArray

    fun acceptInbound(account: ByteArray, pinnedPeerIk: ByteArray?, ct: ByteArray): RatchetInboundBlobs

    fun encrypt(session: ByteArray, plaintext: ByteArray): RatchetEncryptedBlobs

    fun decrypt(session: ByteArray, ct: ByteArray): RatchetDecryptedBlobs

    fun sessionId(session: ByteArray): String

    /** Whether [ct] is a pre-key message; false for a normal message and for anything malformed. */
    fun isPreKey(ct: ByteArray): Boolean

    /** The id of the session a pre-key message builds. @throws RatchetCryptoException MALFORMED */
    fun preKeySessionId(ct: ByteArray): String

    /** The one-time key a pre-key message names, read from its header without decrypting. @throws RatchetCryptoException MALFORMED for a normal or truncated message */
    fun preKeyOneTimeKey(ct: ByteArray): ByteArray
}

/** [RatchetCrypto] over Navia's `RatchetEngine`. */
class NaviaRatchetCrypto(private val engine: RatchetEngine) :
    RatchetCrypto,
    AutoCloseable {

    override fun newAccount(): ByteArray = mapped { engine.newAccount() }

    override fun bundle(account: ByteArray): RatchetBundleBlobs = mapped {
        val bundle = engine.bundle(account)
        RatchetBundleBlobs(bundle.account, bundle.ik, bundle.otk, bundle.kem, bundle.caps.toInt())
    }

    override fun startOutbound(account: ByteArray, peerIk: ByteArray, peerOtk: ByteArray, peerKem: ByteArray, peerCaps: Int): ByteArray = mapped {
        engine.startOutbound(account, peerIk, peerOtk, peerKem, peerCaps.toUByte())
    }

    override fun acceptInbound(account: ByteArray, pinnedPeerIk: ByteArray?, ct: ByteArray): RatchetInboundBlobs = mapped {
        val inbound = engine.acceptInbound(account, pinnedPeerIk, ct)
        RatchetInboundBlobs(inbound.account, inbound.session, inbound.peerIk, inbound.plaintext)
    }

    override fun encrypt(session: ByteArray, plaintext: ByteArray): RatchetEncryptedBlobs = mapped {
        val encrypted = engine.encrypt(session, plaintext)
        RatchetEncryptedBlobs(encrypted.session, encrypted.ct)
    }

    override fun decrypt(session: ByteArray, ct: ByteArray): RatchetDecryptedBlobs = mapped {
        val decrypted = engine.decrypt(session, ct)
        RatchetDecryptedBlobs(decrypted.session, decrypted.plaintext)
    }

    override fun sessionId(session: ByteArray): String = mapped { engine.sessionId(session) }

    override fun isPreKey(ct: ByteArray): Boolean = ratchetIsPreKey(ct)

    override fun preKeySessionId(ct: ByteArray): String = mapped { ratchetPreKeySessionId(ct) }

    override fun preKeyOneTimeKey(ct: ByteArray): ByteArray = mapped { ratchetPreKeyOneTimeKey(ct) }

    override fun close() = engine.close()

    private inline fun <T> mapped(call: () -> T): T = try {
        call()
    } catch (e: RatchetException) {
        throw RatchetCryptoException(e.toFailure())
    }

    private fun RatchetException.toFailure(): RatchetFailure = when (this) {
        is RatchetException.Duplicate -> RatchetFailure.DUPLICATE
        is RatchetException.Gap -> RatchetFailure.GAP
        is RatchetException.BadMac -> RatchetFailure.BAD_MAC
        is RatchetException.MissingOneTimeKey -> RatchetFailure.MISSING_ONE_TIME_KEY
        is RatchetException.MismatchedIdentityKey -> RatchetFailure.MISMATCHED_IDENTITY_KEY
        is RatchetException.NonContributoryKey -> RatchetFailure.NON_CONTRIBUTORY_KEY
        is RatchetException.Malformed -> RatchetFailure.MALFORMED
        is RatchetException.BadPickle -> RatchetFailure.BAD_PICKLE
        is RatchetException.Internal, is RatchetException.InvalidArgument -> RatchetFailure.INTERNAL
    }
}

/**
 * The engine the app talks to: built from the key gate on first use and dropped when the session
 * closes, so no pickle key outlives the session in memory.
 */
interface RatchetCryptoProvider {
    /**
     * The engine of the open session.
     *
     * @throws com.nyx.nyxchat.domain.auth.KeyGateClosedException when no session is open
     */
    fun get(): RatchetCrypto

    /** Drops the engine, wiping its key; the next [get] builds a new one. */
    fun release()
}

/**
 * The production [RatchetCryptoProvider]. The pickle key is derived from the SQLCipher passphrase
 * the key vault holds (HMAC-SHA256 over a fixed label), so it is device-bound and session-bound
 * like the database the pickles live in, and no backup or transfer carries it: the archive key
 * comes from the user's passphrase, and a restored device derives its own pickle key from its own
 * passphrase. The ratchet tables are not exported either ([com.nyx.nyxchat.data.backup.ExportScope]).
 */
@Singleton
class SessionRatchetCryptoProvider @Inject constructor(
    private val keyGate: KeyGate,
) : RatchetCryptoProvider {

    private companion object {
        val LABEL = "nyx/ratchet/pickle-key/v1".toByteArray(Charsets.UTF_8)
    }

    private val lock = Any()
    private var crypto: NaviaRatchetCrypto? = null

    override fun get(): RatchetCrypto = synchronized(lock) {
        // The gate is asked on every call, so a closed session never reuses a cached engine: the
        // build below reads the passphrase, which a closed gate refuses
        if (!keyGate.isOpen) releaseLocked()
        crypto ?: build().also { crypto = it }
    }

    override fun release() = synchronized(lock) { releaseLocked() }

    private fun releaseLocked() {
        crypto?.close()
        crypto = null
    }

    private fun build(): NaviaRatchetCrypto {
        val passphrase = keyGate.dbPassphrase()
        val key = try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(passphrase, "HmacSHA256"))
            mac.doFinal(LABEL)
        } finally {
            passphrase.fill(0)
        }
        return try {
            NaviaRatchetCrypto(RatchetEngine(key))
        } finally {
            key.fill(0)
        }
    }
}

/** At the app lock, drops the engine, so the pickle key does not stay in memory behind the login screen. */
class RatchetEngineCleanup @Inject constructor(
    private val provider: RatchetCryptoProvider,
) : com.nyx.nyxchat.domain.auth.AppLockCleanup {
    override suspend fun onLocked() = provider.release()
}
