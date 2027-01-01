package com.nyx.nyxchat.domain.user.usecase

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.sync.SentSync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/**
 * Renames an existing account.
 *
 * The onboarding counterpart, [com.nyx.nyxchat.domain.onboarding.usecase.SaveUserProfileUseCase],
 * writes into the temporary setup store and would be a no-op from Settings. This one goes to
 * [ControlOutboxRepository], which persists to the encrypted database and owes the new name to
 * every contact and group; the flush runs in the application scope, so leaving Settings right after
 * does not cancel the send.
 *
 * Validation mirrors the onboarding rule exactly — non-blank after trimming, at most
 * [MAX_LENGTH] characters — so a name accepted at setup can always be re-saved. The stricter
 * `ValidationRules.validateDisplayName` (2..25, ASCII-only pattern) is deliberately NOT used
 * here: it would lock accented and non-Latin names created during onboarding out of ever being
 * edited again.
 */
class UpdateDisplayNameUseCase
@Inject
constructor(
    private val controlOutbox: ControlOutboxRepository,
    private val flush: FlushControlOutboxUseCase,
    @ApplicationScope private val scope: CoroutineScope,
    private val sync: dagger.Lazy<SentSync> = dagger.Lazy { SentSync.None },
) : UseCase<UpdateDisplayNameUseCase.Params, UpdateDisplayNameUseCase.Result> {
    companion object {
        /** Matches the cap enforced by the onboarding screen and use case. */
        const val MAX_LENGTH = 50
    }

    data class Params(
        val displayName: String,
    )

    sealed class Result {
        data object Success : Result()

        /**
         * The name failed validation. Carries a [Reason] rather than a message so the
         * presentation layer can resolve a localized string — domain code holds no Context.
         */
        data class Invalid(val reason: Reason) : Result()

        data class Error(val message: String) : Result()

        enum class Reason {
            EMPTY,
            TOO_LONG,
        }
    }

    override suspend fun invoke(params: Params): Result = try {
        val trimmed = params.displayName.trim()
        when {
            trimmed.isEmpty() -> Result.Invalid(Result.Reason.EMPTY)
            trimmed.length > MAX_LENGTH -> Result.Invalid(Result.Reason.TOO_LONG)
            else -> {
                val before = controlOutbox.displayName()
                if (!controlOutbox.setDisplayName(trimmed)) {
                    Result.Error("The name can no longer be revised")
                } else {
                    scope.launch {
                        // The other devices hear of a name that changed, not of the same one saved again. Queued first, as the flush waits on contacts
                        if (trimmed != before) sync.get().settingsChanged(name = trimmed)
                        flush()
                    }
                    Result.Success
                }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.Error(e.message ?: "Failed to update the display name")
    }
}
