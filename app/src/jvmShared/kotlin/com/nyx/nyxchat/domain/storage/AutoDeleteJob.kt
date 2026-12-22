package com.nyx.nyxchat.domain.storage

import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.auth.usableOrFalse
import com.nyx.nyxchat.domain.storage.usecase.RunAutoDeleteUseCase
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

/** What one run of the auto-delete job came to. */
enum class AutoDeleteOutcome {
    /** No usable session: the job touched nothing and ends; tomorrow's run tries again. */
    NO_SESSION,

    /** The setting is off. */
    OFF,

    DONE,

    /** The pass failed; WorkManager's back-off tries again. */
    RETRY,
}

/**
 * The body of the daily auto-delete. Like the transfer job it checks `sessionUsable` first, before
 * it builds anything that reaches the database: the use case is a `dagger.Lazy`, so a job the
 * system starts in a process with no PIN builds nothing that holds a key and ends with
 * [AutoDeleteOutcome.NO_SESSION].
 */
class AutoDeleteJob(
    private val session: SessionUsableCheck,
    private val runAutoDelete: () -> RunAutoDeleteUseCase,
) {
    @Inject
    constructor(session: SessionUsableCheck, runAutoDelete: dagger.Lazy<RunAutoDeleteUseCase>) : this(session, { runAutoDelete.get() })

    suspend fun run(): AutoDeleteOutcome {
        // Any failure to reach the session or the database (a locked one throws) is "no session", never a partial pass
        val usable = session.usableOrFalse()
        if (!usable) return AutoDeleteOutcome.NO_SESSION
        return try {
            val result = runAutoDelete()() ?: return AutoDeleteOutcome.OFF
            // Counts only: never a name, an id or a path
            Logger.d(TAG, "Auto-delete removed ${result.messages} messages and ${result.media.items} media files")
            AutoDeleteOutcome.DONE
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Auto-delete failed: ${e.javaClass.simpleName}")
            AutoDeleteOutcome.RETRY
        }
    }

    private companion object {
        const val TAG = "AutoDeleteJob"
    }
}
