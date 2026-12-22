package com.nyx.nyxchat.desktop.shell

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import com.nyx.nyxchat.di.ApplicationScope

enum class WorkOutcome { DONE, RETRY }

/**
 * Deferred and periodic work for what WorkManager does on the phone. On a computer the process is the only place work can run:
 * nothing survives it, so what must outlive a restart is read back from the database at start-up, as the outbox is.
 */
interface BackgroundWork {
    /** Runs [work] once after [delayMs]. A [WorkOutcome.RETRY] runs it again after a back-off that doubles from 30 s up to 5 h. Under a name already scheduled, [keepExisting] leaves that one and drops this call; otherwise this one replaces it. */
    fun runOnce(name: String, delayMs: Long, keepExisting: Boolean = false, work: suspend () -> WorkOutcome)

    /** Runs [work] every [intervalMs], first after one interval. A name already scheduled is left as it is. */
    fun runEvery(name: String, intervalMs: Long, work: suspend () -> Unit)

    fun cancel(name: String)
}

@Singleton
class InProcessBackgroundWork @Inject constructor(@ApplicationScope private val scope: CoroutineScope) : BackgroundWork {
    private val jobs = HashMap<String, Job>()

    override fun runOnce(name: String, delayMs: Long, keepExisting: Boolean, work: suspend () -> WorkOutcome) {
        schedule(name, keepExisting) {
            delay(delayMs)
            var backoff = FIRST_BACKOFF_MS
            while (work() == WorkOutcome.RETRY) {
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
            }
        }
    }

    override fun runEvery(name: String, intervalMs: Long, work: suspend () -> Unit) {
        schedule(name, keepExisting = true) {
            while (isActive) {
                delay(intervalMs)
                work()
            }
        }
    }

    override fun cancel(name: String) {
        synchronized(jobs) { jobs.remove(name) }?.cancel()
    }

    private fun schedule(name: String, keepExisting: Boolean, body: suspend CoroutineScope.() -> Unit) {
        synchronized(jobs) {
            val current = jobs[name]
            if (current?.isActive == true) {
                if (keepExisting) return
                current.cancel()
            }
            jobs[name] = scope.launch(block = body)
        }
    }

    private companion object {
        const val FIRST_BACKOFF_MS = 30_000L
        const val MAX_BACKOFF_MS = 5 * 60 * 60 * 1000L
    }
}
