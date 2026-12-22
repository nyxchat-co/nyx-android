package com.nyx.nyxchat.domain.backup

import com.nyx.nyxchat.domain.auth.SessionOpenWaiting
import com.nyx.nyxchat.domain.storage.AutoDeleteJob
import com.nyx.nyxchat.domain.storage.AutoDeletePeriod
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.domain.storage.StorageSettings
import com.nyx.nyxchat.domain.storage.StorageWorkScheduler
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/** How often Nyx nudges the user to back up. */
enum class BackupReminderInterval(val days: Int?) {
    OFF(null),
    WEEKLY(7),
    MONTHLY(30),
}

/**
 * The reminder's state: its interval, the last successful backup, and the two instants the
 * decision needs. Plain preferences, readable while the app is locked, because the reminder runs
 * without a session and holds nothing but times.
 */
interface BackupReminderSettings {
    fun interval(): BackupReminderInterval

    fun setInterval(interval: BackupReminderInterval)

    /** When a backup file last finished (`last_backup_at`), or null if none ever did. */
    fun lastBackupAt(): Long?

    fun setLastBackupAt(at: Long)

    /** When the reminder started counting for a user who never backed up: the first main-screen visit after setup, or the first look at the Backup screen. */
    fun startedAt(): Long?

    fun setStartedAt(at: Long)

    /** When a reminder was last posted. */
    fun lastRemindedAt(): Long?

    fun setLastRemindedAt(at: Long)
}

/** What the periodic check decided. */
sealed interface ReminderDecision {
    data object Nothing : ReminderDecision

    /** The user never backed up and the interval has passed since the reminder started. */
    data object NeverBackedUp : ReminderDecision

    data class DaysSinceBackup(val days: Int) : ReminderDecision
}

object BackupReminderPolicy {
    /**
     * Remind once the interval has passed since the last backup, or since the reminder started when
     * there is none, and at most once per interval.
     */
    fun decide(
        now: Long,
        interval: BackupReminderInterval,
        lastBackupAt: Long?,
        startedAt: Long?,
        lastRemindedAt: Long?,
    ): ReminderDecision {
        val days = interval.days ?: return ReminderDecision.Nothing
        val period = TimeUnit.DAYS.toMillis(days.toLong())
        val reference = lastBackupAt ?: startedAt ?: return ReminderDecision.Nothing
        if (now - reference < period) return ReminderDecision.Nothing
        if (lastRemindedAt != null && now - lastRemindedAt < period) return ReminderDecision.Nothing
        return if (lastBackupAt == null) {
            ReminderDecision.NeverBackedUp
        } else {
            ReminderDecision.DaysSinceBackup(TimeUnit.MILLISECONDS.toDays(now - lastBackupAt).toInt())
        }
    }
}

/** Shows the reminder. It carries no message content. */
interface BackupReminderNotifier {
    /** Whether it was posted: false with the permission or the channel off, or on a failure. */
    fun show(decision: ReminderDecision): Boolean
}

/** The periodic check: decides, and posts when the decision says so. Returns whether it posted. */
class RunBackupReminderUseCase @Inject constructor(
    private val settings: BackupReminderSettings,
    private val clock: StorageClock,
    private val notifier: BackupReminderNotifier,
) {
    operator fun invoke(): Boolean {
        val now = clock.nowMillis()
        val decision = BackupReminderPolicy.decide(now, settings.interval(), settings.lastBackupAt(), settings.startedAt(), settings.lastRemindedAt())
        if (decision == ReminderDecision.Nothing) return false
        // Counted as reminded only when it was posted, so a user who turns notifications on is reminded then
        if (!notifier.show(decision)) return false
        settings.setLastRemindedAt(now)
        return true
    }
}

/**
 * Run each time the main screen opens after the PIN: starts the reminder's count the first time,
 * so a user who never backed up is reminded one interval later, and makes sure the daily work
 * matches the settings (it is also what schedules the default monthly reminder).
 */
class StartStorageWorkUseCase @Inject constructor(
    private val settings: BackupReminderSettings,
    private val storage: StorageSettings,
    private val clock: StorageClock,
    private val scheduler: StorageWorkScheduler,
    private val session: SessionOpenWaiting,
    private val autoDelete: AutoDeleteJob,
) {
    /**
     * Also runs the auto-delete pass when it is on and has not run to the end for more than a
     * day: the daily job needs the session, so on a phone that is rarely unlocked at the right
     * time it would hardly ever run. Here the PIN has just been entered and Navia is still
     * opening, so the pass waits for the session to open ([SessionOpenWaiting]) and then runs; it
     * does not run once and give up on [com.nyx.nyxchat.domain.storage.AutoDeleteOutcome.NO_SESSION].
     * With no pass due it does not wait. The wait ends with the caller's scope.
     */
    suspend operator fun invoke() {
        val now = clock.nowMillis()
        // Before the wait for the session: the count and the plan read plain preferences only
        if (settings.startedAt() == null) settings.setStartedAt(now)
        scheduler.refresh()
        val lastRun = storage.lastAutoDeleteAt()
        if (storage.autoDeletePeriod() != AutoDeletePeriod.OFF && (lastRun == null || now - lastRun > TimeUnit.DAYS.toMillis(1))) {
            session.waitUntilSessionOpen()
            autoDelete.run()
        }
    }
}

/** Starts the reminder's count when the user first opens the Backup screen, if nothing started it before. */
class StartBackupReminderUseCase @Inject constructor(
    private val settings: BackupReminderSettings,
    private val clock: StorageClock,
) {
    operator fun invoke() {
        if (settings.startedAt() == null) settings.setStartedAt(clock.nowMillis())
    }
}

class GetBackupReminderIntervalUseCase @Inject constructor(private val settings: BackupReminderSettings) {
    operator fun invoke(): BackupReminderInterval = settings.interval()
}

class SetBackupReminderIntervalUseCase @Inject constructor(
    private val settings: BackupReminderSettings,
    private val clock: StorageClock,
    private val scheduler: StorageWorkScheduler,
) {
    operator fun invoke(interval: BackupReminderInterval) {
        settings.setInterval(interval)
        if (settings.startedAt() == null) settings.setStartedAt(clock.nowMillis())
        scheduler.refresh()
    }
}
