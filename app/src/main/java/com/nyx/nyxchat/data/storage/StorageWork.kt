package com.nyx.nyxchat.data.storage

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import com.nyx.nyxchat.data.attachments.transfer.TransferWorkerFactory
import com.nyx.nyxchat.data.diag.DiagUploadWorkerFactory
import com.nyx.nyxchat.data.schedule.ScheduledSendWorkerFactory
import com.nyx.nyxchat.data.wake.WakeLogWorkerFactory
import com.nyx.nyxchat.domain.backup.BackupReminderInterval
import com.nyx.nyxchat.domain.backup.BackupReminderSettings
import com.nyx.nyxchat.domain.backup.RunBackupReminderUseCase
import com.nyx.nyxchat.domain.storage.AutoDeleteJob
import com.nyx.nyxchat.domain.storage.AutoDeleteOutcome
import com.nyx.nyxchat.domain.storage.AutoDeletePeriod
import com.nyx.nyxchat.domain.storage.StorageSettings
import com.nyx.nyxchat.domain.storage.StorageWorkScheduler
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

class AutoDeleteWorker(
    context: Context,
    params: WorkerParameters,
    private val job: dagger.Lazy<AutoDeleteJob>,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = when (job.get().run()) {
        AutoDeleteOutcome.RETRY -> Result.retry()
        AutoDeleteOutcome.NO_SESSION, AutoDeleteOutcome.OFF, AutoDeleteOutcome.DONE -> Result.success()
    }
}

/** The backup reminder's check. It reads plain preferences only, so it runs with the app locked. */
class BackupReminderWorker(
    context: Context,
    params: WorkerParameters,
    private val reminder: dagger.Lazy<RunBackupReminderUseCase>,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        reminder.get()()
        Result.success()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w("BackupReminderWorker", "Reminder not posted: ${e.javaClass.simpleName}")
        Result.success()
    }
}

/** Builds the two workers of this feature; every other class name is left to the next factory. */
@Singleton
class StorageWorkerFactory @Inject constructor(
    private val autoDelete: dagger.Lazy<AutoDeleteJob>,
    private val reminder: dagger.Lazy<RunBackupReminderUseCase>,
) : WorkerFactory() {
    override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? = when (workerClassName) {
        AutoDeleteWorker::class.java.name -> AutoDeleteWorker(appContext, workerParameters, autoDelete)
        BackupReminderWorker::class.java.name -> BackupReminderWorker(appContext, workerParameters, reminder)
        else -> null
    }
}

/** Keeps the two daily jobs scheduled while their setting is on, and cancels them when it is off. */
@Singleton
class WorkManagerStorageScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val storage: StorageSettings,
    private val reminder: BackupReminderSettings,
) : StorageWorkScheduler {
    override fun refresh() {
        try {
            val manager = WorkManager.getInstance(context)
            if (storage.autoDeletePeriod() == AutoDeletePeriod.OFF) {
                manager.cancelUniqueWork(AUTO_DELETE_WORK)
            } else {
                manager.enqueueUniquePeriodicWork(
                    AUTO_DELETE_WORK,
                    ExistingPeriodicWorkPolicy.KEEP,
                    PeriodicWorkRequestBuilder<AutoDeleteWorker>(1, TimeUnit.DAYS)
                        .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                        // A period the user confirmed ran its pass at once; the schedule never runs one unconfirmed
                        .setInitialDelay(1, TimeUnit.DAYS)
                        .build(),
                )
            }
            if (reminder.interval() == BackupReminderInterval.OFF) {
                manager.cancelUniqueWork(REMINDER_WORK)
            } else {
                manager.enqueueUniquePeriodicWork(
                    REMINDER_WORK,
                    ExistingPeriodicWorkPolicy.KEEP,
                    PeriodicWorkRequestBuilder<BackupReminderWorker>(1, TimeUnit.DAYS).build(),
                )
            }
        } catch (e: RuntimeException) {
            Logger.w("StorageScheduler", "Work not scheduled: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val AUTO_DELETE_WORK = "storage_auto_delete"
        const val REMINDER_WORK = "backup_reminder"
    }
}

/**
 * WorkManager's one worker factory: the transfer worker's factory first, then this feature's, then the scheduled send's, then the wake log's, then the diagnostic upload's. Every
 * dependency is a `dagger.Lazy`, so building it, and a worker with it, builds nothing that holds a key.
 */
@Singleton
class AppWorkerFactory @Inject constructor(
    private val transfers: dagger.Lazy<TransferWorkerFactory>,
    private val storage: dagger.Lazy<StorageWorkerFactory>,
    private val scheduledSend: dagger.Lazy<ScheduledSendWorkerFactory>,
    private val wakeLog: dagger.Lazy<WakeLogWorkerFactory>,
    private val diag: dagger.Lazy<DiagUploadWorkerFactory>,
) : WorkerFactory() {
    override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? = transfers.get().createWorker(appContext, workerClassName, workerParameters)
        ?: storage.get().createWorker(appContext, workerClassName, workerParameters)
        ?: scheduledSend.get().createWorker(appContext, workerClassName, workerParameters)
        ?: wakeLog.get().createWorker(appContext, workerClassName, workerParameters)
        ?: diag.get().createWorker(appContext, workerClassName, workerParameters)
}
