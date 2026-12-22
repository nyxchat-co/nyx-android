package com.nyx.nyxchat.domain.backup

import com.nyx.nyxchat.utils.logging.Logger
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/**
 * What a restore that was cut off (the process died, the phone lost power) left behind. The archive
 * marks a restore as pending before it writes anything and clears the mark once setup completed or
 * everything written was undone.
 */
interface RestoreRecovery {
    /** True while a restore's `restore_pending` mark is set. Reads a flag; opens nothing. */
    fun isPending(): Boolean

    /** Undoes an interrupted restore. Needs the key gate open, so it cannot run before the PIN. */
    suspend fun recover()
}

/**
 * Wipes the leftovers of an interrupted restore, once the key gate is open: right after the PIN is
 * set during onboarding, and at every unlock. Does nothing when no restore is pending, and never
 * throws: a recovery that fails leaves the mark set, and the next call tries again.
 */
class RecoverInterruptedRestoreUseCase @Inject constructor(
    private val recovery: RestoreRecovery,
) {
    suspend operator fun invoke() {
        try {
            if (recovery.isPending()) recovery.recover()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Interrupted restore not recovered: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "RecoverRestore"
    }
}
