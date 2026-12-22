package com.nyx.nyxchat.domain.pay

import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The signed keys document of the issuer (`docs/protocols/pay.md`, "Keys document") as this device
 * holds it. A document is used only while it verifies under a directory key at the time of use, so
 * one past its `expires_at` stops working with no refresh; a newer one is fetched when the held one
 * lacks the epoch asked for or no longer verifies. The highest version ever accepted is the
 * `min_version` of every check, so a stale or replayed document is refused, never served again.
 */
@Singleton
class PayKeys internal constructor(
    private val crypto: PayCrypto,
    private val directory: PayDirectoryKeys,
    private val source: PayKeysSource,
    private val store: PayStateStore,
    private val clock: () -> Long,
) {
    @Inject
    constructor(crypto: PayCrypto, directory: PayDirectoryKeys, source: PayKeysSource, store: PayStateStore) : this(crypto, directory, source, store, System::currentTimeMillis)

    /** A batch of tokens blinded for [epoch] under a verified document, or null when no document with that epoch can be had. */
    suspend fun blind(epoch: String): BlindedBatch? {
        val document = documentWith(epoch) ?: return null
        val key = directory.keyFor(document) ?: return null
        return try {
            val count = verify(document, key)?.batch ?: return null
            crypto.blind(document, key, store.highestVersion, clock() / 1000, epoch, count)
        } catch (e: PayCryptoException) {
            Logger.w(TAG, "Tokens not blinded: ${e.code}")
            null
        }
    }

    /** Whether a verified document with [epoch] is held or can be had; the paywall's buy button waits for it. */
    suspend fun hasFor(epoch: String): Boolean = documentWith(epoch) != null

    private suspend fun documentWith(epoch: String): String? {
        store.document?.let { held -> if (verifiedWith(held, epoch)) return held }
        val fetched = try {
            source.fetch()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Keys document not fetched: ${e.javaClass.simpleName}")
            null
        } ?: return null
        val key = directory.keyFor(fetched) ?: return null
        val verified = verify(fetched, key) ?: return null
        if (epoch !in verified.epochs) return null
        store.accept(fetched, verified.version)
        return fetched
    }

    private fun verifiedWith(document: String, epoch: String): Boolean {
        val key = directory.keyFor(document) ?: return false
        return verify(document, key)?.let { epoch in it.epochs } == true
    }

    private fun verify(document: String, key: ByteArray): VerifiedKeys? = try {
        val now = clock() / 1000
        crypto.verifyKeys(document, key, store.highestVersion, now).takeIf { it.version >= store.highestVersion && it.expiresAtSeconds > now }
    } catch (e: PayCryptoException) {
        Logger.w(TAG, "Keys document refused: ${e.code}")
        null
    }

    private companion object {
        const val TAG = "PayKeys"
    }
}
