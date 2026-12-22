package com.nyx.nyxchat.domain.crypto

/**
 * Argon2id over a secret, 32 bytes out. The seam [PinKek] derives through, so the JVM tests run it
 * over a fast fake. The caller zeroes [secret] and the returned key.
 */
interface Argon2Kdf {
    /** @throws Exception when the parameters are refused or the derivation fails */
    suspend fun derive(secret: ByteArray, salt: ByteArray, params: Argon2Params): ByteArray
}
