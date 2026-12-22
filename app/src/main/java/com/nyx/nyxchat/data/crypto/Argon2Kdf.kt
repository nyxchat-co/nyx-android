package com.nyx.nyxchat.data.crypto

import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.crypto.Argon2Kdf
import com.nyx.nyxchat.domain.crypto.Argon2Params
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import uniffi.navia_core.deriveKeyArgon2id
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [Argon2Kdf] on Navia's `deriveKeyArgon2id`, which needs no open `DidComInterface`. Runs on IO.
 */
@Singleton
class NaviaArgon2Kdf
@Inject
constructor(
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : Argon2Kdf {
    override suspend fun derive(secret: ByteArray, salt: ByteArray, params: Argon2Params): ByteArray = withContext(ioDispatcher) {
        deriveKeyArgon2id(secret, salt, params.memoryKib.toUInt(), params.iterations.toUInt(), params.parallelism.toUInt())
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class Argon2Module {
    @Binds
    abstract fun bindArgon2Kdf(impl: NaviaArgon2Kdf): Argon2Kdf
}
