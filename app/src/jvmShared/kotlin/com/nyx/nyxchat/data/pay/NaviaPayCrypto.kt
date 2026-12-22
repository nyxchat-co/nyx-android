package com.nyx.nyxchat.data.pay

import com.nyx.nyxchat.domain.pay.BlindedBatch
import com.nyx.nyxchat.domain.pay.PayCrypto
import com.nyx.nyxchat.domain.pay.PayCryptoException
import com.nyx.nyxchat.domain.pay.VerifiedKeys
import uniffi.navia_core.PayException
import uniffi.navia_core.payBlindBatch
import uniffi.navia_core.payFinalizeBatch
import uniffi.navia_core.payVerifyKeysDocument
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/** [PayCrypto] over the navia exports; the blinding state and the tokens only ever cross as byte arrays. */
@Singleton
class NaviaPayCrypto @Inject constructor() : PayCrypto {
    override fun verifyKeys(json: String, directoryKey: ByteArray, minVersion: Long, nowSeconds: Long): VerifiedKeys = guarded {
        val keys = payVerifyKeysDocument(json, directoryKey, minVersion.toULong(), nowSeconds)
        VerifiedKeys(json, keys.version.toLong(), keys.batch.toInt(), keys.keys.mapTo(HashSet()) { it.epoch }, Instant.parse(keys.expiresAt).epochSecond)
    }

    override fun blind(json: String, directoryKey: ByteArray, minVersion: Long, nowSeconds: Long, epoch: String, count: Int): BlindedBatch = guarded {
        val blinded = payBlindBatch(json, directoryKey, minVersion.toULong(), nowSeconds, epoch, count.toUInt())
        BlindedBatch(blinded.request, blinded.state)
    }

    override fun finalize(state: ByteArray, response: ByteArray): List<ByteArray> = guarded { payFinalizeBatch(state, response) }

    private fun codeOf(e: PayException): String = when (e) {
        is PayException.MalformedDocument -> "malformed_document"
        is PayException.NotSigned -> PayCryptoException.NOT_SIGNED
        is PayException.Expired -> PayCryptoException.EXPIRED
        is PayException.Rollback -> PayCryptoException.ROLLBACK
        is PayException.UnknownEpoch -> "unknown_epoch"
        is PayException.InvalidArgument -> "invalid_argument"
        is PayException.BadState -> PayCryptoException.BAD_STATE
        is PayException.BadResponse -> "bad_response"
        else -> "internal"
    }

    private fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: PayException) {
        throw PayCryptoException(codeOf(e))
    }
}
