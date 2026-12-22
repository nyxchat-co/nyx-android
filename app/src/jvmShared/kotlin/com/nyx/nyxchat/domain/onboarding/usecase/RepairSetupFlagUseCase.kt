package com.nyx.nyxchat.domain.onboarding.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

/**
 * Brings back the setup flag of a device whose key vault is committed and whose flag was lost
 * ([GetStartDestinationUseCase]'s LOGIN with `checkFailed`), once a PIN has opened that vault.
 *
 * Without it the login pad shows, the PIN unlocks, and the next launch is in the same state: no
 * profile can be read (it is read only while the flag is set), so the app never shows the user's
 * name or settings again. Best effort: a failed write is logged and the login goes on, the next PIN
 * repairs it.
 */
class RepairSetupFlagUseCase @Inject constructor(
    private val userRepository: UserRepository,
) : NoParamsUseCase<Unit> {
    override suspend fun invoke() {
        try {
            if (!userRepository.isSetupComplete()) {
                userRepository.repairSetupFlag()
                Logger.i(TAG, "Setup flag written again after a PIN opened the vault")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.w(TAG, "Could not write the setup flag again: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "RepairSetupFlag"
    }
}
