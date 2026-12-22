package com.nyx.nyxchat.ui.backup

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.backup.BackupFailure
import com.nyx.nyxchat.domain.backup.BackupOutput
import com.nyx.nyxchat.domain.backup.BackupResult
import com.nyx.nyxchat.domain.backup.BackupSummary
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.backup.CreateBackupUseCase
import com.nyx.nyxchat.domain.backup.discardQuietly
import com.nyx.nyxchat.domain.transfer.TransferForeground
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/** Where the backup file write is. */
sealed interface BackupWriteState {
    /** Nothing is being written and no outcome is waiting to be seen. */
    data object Idle : BackupWriteState

    /** The file is being written; [bytes] is how much of the archive is out. */
    data class Working(val bytes: Long) : BackupWriteState

    data class Done(val summary: BackupSummary) : BackupWriteState

    data class Failed(val failure: BackupFailure) : BackupWriteState
}

/**
 * The write of the backup file, in the application scope rather than the screen's view model.
 *
 * The app lock clears the screens at its deadline; a write that ended there would leave a
 * partial file on a phone whose owner only locked it. The write holds the session open
 * ([BackupWorkHold]) until it ends, and the screen observes [state] and shows it again after the
 * next unlock. The use case is [Lazy]: the login screen reads this run before the PIN unlock, and
 * building it then would open the encrypted database behind the key gate. A finished outcome stays until the user has seen it ([markSeen], [screenGone]).
 */
@Singleton
class BackupWriteRun @Inject constructor(
    private val createBackup: Lazy<CreateBackupUseCase>,
    private val foreground: TransferForeground,
    private val workHold: BackupWorkHold,
    @ApplicationScope appScope: CoroutineScope,
) {
    private val _state = MutableStateFlow<BackupWriteState>(BackupWriteState.Idle)
    val state: StateFlow<BackupWriteState> = _state.asStateFlow()

    /** The write's coroutine runs on the main thread, as the screen's did, so its fields need no lock. */
    private val scope = CoroutineScope(appScope.coroutineContext + Dispatchers.Main.immediate)

    private var job: Job? = null
    private var outcomeSeen = false

    init {
        workHold.onStop(::stopAndWait)
    }

    /** Ends a running write and waits until its file is discarded; for a logout or an erase of the phone. */
    private suspend fun stopAndWait() {
        val running = job ?: return
        running.cancel()
        running.join()
    }

    /**
     * Writes the archive to [output], sealed with [passphrase], which is wiped when the write ends.
     * A write already running keeps the file it has; this one is refused and discarded.
     */
    fun start(output: BackupOutput, passphrase: CharArray, includeMedia: Boolean) {
        if (_state.value is BackupWriteState.Working) {
            passphrase.fill('\u0000')
            output.discardQuietly()
            return
        }
        outcomeSeen = false
        _state.value = BackupWriteState.Working(0)
        job = scope.launch {
            foreground.start(sending = true)
            // The session close after an app lock waits for the write.
            workHold.acquire()
            var succeeded = false
            try {
                val stream = output.open()
                val result = if (stream == null) {
                    BackupResult.Failed(BackupFailure.Io())
                } else {
                    createBackup.get()(stream, passphrase, includeMedia) { progress ->
                        _state.update { if (it is BackupWriteState.Working) BackupWriteState.Working(progress.bytes) else it }
                    }
                }
                succeeded = result is BackupResult.Success
                _state.value = when (result) {
                    is BackupResult.Success -> BackupWriteState.Done(result.value)
                    is BackupResult.Failed -> BackupWriteState.Failed(result.failure)
                }
            } catch (e: CancellationException) {
                _state.value = BackupWriteState.Idle
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Backup failed: ${e.javaClass.simpleName}")
                _state.value = BackupWriteState.Failed(BackupFailure.Io(e))
            } finally {
                passphrase.fill('\u0000')
                withContext(NonCancellable) {
                    if (!succeeded) output.discardQuietly()
                    workHold.release()
                    foreground.stop()
                }
            }
        }
    }

    /** Stops a running write; the file is left partial and removed, and the state returns to [BackupWriteState.Idle]. */
    fun cancel() {
        job?.cancel()
    }

    /** Clears a finished outcome; a running write is left alone. */
    fun acknowledge() {
        if (_state.value !is BackupWriteState.Working) _state.value = BackupWriteState.Idle
        outcomeSeen = false
    }

    /** The screen showed the user how the write ended. */
    fun markSeen() {
        if (_state.value !is BackupWriteState.Working) outcomeSeen = true
    }

    /**
     * The screen is gone. An outcome the user has seen is cleared; one they have not (the lock
     * cleared the screen first) stays for the next visit.
     */
    fun screenGone() {
        if (outcomeSeen) acknowledge()
    }

    private companion object {
        const val TAG = "BackupWriteRun"
    }
}
