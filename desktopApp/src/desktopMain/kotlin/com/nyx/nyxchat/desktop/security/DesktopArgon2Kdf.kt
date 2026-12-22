package com.nyx.nyxchat.desktop.security

import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.crypto.Argon2Kdf
import com.nyx.nyxchat.domain.crypto.Argon2Params
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters

@Singleton
class DesktopArgon2Kdf @Inject constructor(@IoDispatcher private val ioDispatcher: CoroutineDispatcher) : Argon2Kdf {
    override suspend fun derive(secret: ByteArray, salt: ByteArray, params: Argon2Params): ByteArray = withContext(ioDispatcher) {
        val argon2 = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(salt)
            .withMemoryAsKB(params.memoryKib)
            .withIterations(params.iterations)
            .withParallelism(params.parallelism)
            .build()
        ByteArray(KEY_BYTES).also { out -> Argon2BytesGenerator().apply { init(argon2) }.generateBytes(secret, out) }
    }

    private companion object {
        const val KEY_BYTES = 32
    }
}
