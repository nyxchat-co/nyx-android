package com.nyx.nyxchat.domain.security.usecase

import com.nyx.nyxchat.domain.NoParamsSyncUseCase
import com.nyx.nyxchat.domain.repository.SecurityRepository
import com.nyx.nyxchat.domain.security.AppLockTimeout
import javax.inject.Inject

/**
 * Reads the user's chosen app-lock timeout.
 *
 * Synchronous on purpose. Its other caller,
 * [com.nyx.nyxchat.ui.security.AppLockObserver], runs inside a `ProcessLifecycleOwner.onStart`
 * callback and has to decide whether to lock *before* the frame that would otherwise show
 * authenticated content. Suspending here would hand the attacker a window in which decrypted
 * conversations are on screen while the coroutine is still resolving the timeout. The read
 * itself is a single long out of `EncryptedSharedPreferences`, which SharedPreferences has
 * already loaded into memory by the time any lifecycle callback fires.
 */
class GetAppLockTimeoutUseCase
@Inject
constructor(
    private val securityRepository: SecurityRepository,
) : NoParamsSyncUseCase<AppLockTimeout> {
    override fun invoke(): AppLockTimeout = AppLockTimeout.fromMillisOrDefault(securityRepository.getAppLockTimeoutMs())
}
