package com.nyx.nyxchat.domain.security.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.repository.SecurityRepository
import com.nyx.nyxchat.domain.security.AppLockTimeout
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/**
 * Persists the user's app-lock timeout choice.
 *
 * Takes the [AppLockTimeout] rung rather than a raw millisecond count so an arbitrary value can
 * never reach storage — the enum is the whitelist.
 */
class SetAppLockTimeoutUseCase
@Inject
constructor(
    private val securityRepository: SecurityRepository,
) : UseCase<SetAppLockTimeoutUseCase.Params, SetAppLockTimeoutUseCase.Result> {
    data class Params(
        val timeout: AppLockTimeout,
    )

    sealed class Result {
        data object Success : Result()

        data class Error(val message: String) : Result()
    }

    override suspend fun invoke(params: Params): Result = try {
        securityRepository.setAppLockTimeoutMs(params.timeout.millis)
        Result.Success
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.Error(e.message ?: "Failed to save the app lock timeout")
    }
}
