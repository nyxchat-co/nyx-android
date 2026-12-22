package com.nyx.nyxchat.data.wake

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The closed app's check of the wake log, every 30 minutes with a network (`docs/protocols/mailboxes.md`, "The wake log"). It
 * has no input and reads no database: [WakeLogPass] is built from the Tor controller, the log
 * reader and the wake store, so it works before the PIN.
 */
class WakeLogWorker(
    context: Context,
    params: WorkerParameters,
    private val pass: dagger.Lazy<WakeLogPass>,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = if (pass.get().run()) Result.success() else Result.retry()
}

/** Builds [WakeLogWorker]; every other class name is left to the next factory. */
@Singleton
class WakeLogWorkerFactory @Inject constructor(
    private val pass: dagger.Lazy<WakeLogPass>,
) : WorkerFactory() {
    override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? = when (workerClassName) {
        WakeLogWorker::class.java.name -> WakeLogWorker(appContext, workerParameters, pass)
        else -> null
    }
}

@Singleton
class WorkWakeLogScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: WakeTagStore,
) : WakeLogScheduler {
    override fun sync() {
        try {
            val manager = WorkManager.getInstance(context)
            if (store.read().slots.isEmpty()) {
                manager.cancelUniqueWork(WORK)
            } else {
                manager.enqueueUniquePeriodicWork(
                    WORK,
                    ExistingPeriodicWorkPolicy.KEEP,
                    PeriodicWorkRequestBuilder<WakeLogWorker>(AppConstants.Mailbox.WAKE_JOB_INTERVAL_MIN, TimeUnit.MINUTES)
                        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                        .build(),
                )
            }
        } catch (e: RuntimeException) {
            Logger.w(TAG, "Wake job not scheduled: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "WakeLogScheduler"
        const val WORK = "wake_log"
    }
}
