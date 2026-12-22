package com.nyx.nyxchat.data.schedule

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The scheduled send's fallback job, for a device that does not let the app set an exact alarm
 * ([AndroidScheduledSendAlarm]): it runs at the earliest scheduled time, or soon after, and
 * sends what is due when the app is unlocked. It has no input: the rows are the queue.
 */
class ScheduledSendWorker(
    context: Context,
    params: WorkerParameters,
    private val wake: dagger.Lazy<ScheduledSendWake>,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = if (wake.get().run()) Result.success() else Result.retry()
}

/** Builds [ScheduledSendWorker]; every other class name is left to the next factory. */
@Singleton
class ScheduledSendWorkerFactory @Inject constructor(
    private val wake: dagger.Lazy<ScheduledSendWake>,
) : WorkerFactory() {
    override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? = when (workerClassName) {
        ScheduledSendWorker::class.java.name -> ScheduledSendWorker(appContext, workerParameters, wake)
        else -> null
    }
}
