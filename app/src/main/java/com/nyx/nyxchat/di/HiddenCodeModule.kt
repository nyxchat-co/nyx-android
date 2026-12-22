package com.nyx.nyxchat.di

import com.nyx.nyxchat.data.crypto.KeyVault
import com.nyx.nyxchat.data.security.HiddenCodeRepositoryImpl
import com.nyx.nyxchat.domain.auth.AppLockCleanup
import com.nyx.nyxchat.domain.hidden.HiddenCodeTagger
import com.nyx.nyxchat.domain.hidden.HiddenReveal
import com.nyx.nyxchat.domain.hidden.repository.HiddenCodeRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Singleton

/**
 * Bindings of the secret code that reveals the hidden chats. The code's tag is made by the key
 * vault; the repository that checks candidates and the reveal state both drop what they hold in
 * memory when the app locks.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class HiddenCodeModule {
    @Binds
    abstract fun bindHiddenCodeTagger(vault: KeyVault): HiddenCodeTagger

    @Binds
    @Singleton
    abstract fun bindHiddenCodeRepository(impl: HiddenCodeRepositoryImpl): HiddenCodeRepository

    /** The lock clears the count of wrong guesses. */
    @Binds
    @IntoSet
    abstract fun bindHiddenCodeLockCleanup(impl: HiddenCodeRepositoryImpl): AppLockCleanup

    /** The lock closes the hidden list. */
    @Binds
    @IntoSet
    abstract fun bindHiddenRevealLockCleanup(reveal: HiddenReveal): AppLockCleanup
}
