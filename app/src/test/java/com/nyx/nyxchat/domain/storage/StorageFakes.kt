package com.nyx.nyxchat.domain.storage

import com.nyx.nyxchat.domain.auth.SessionOpenWaiting
import com.nyx.nyxchat.domain.backup.BackupReminderInterval
import com.nyx.nyxchat.domain.backup.BackupReminderNotifier
import com.nyx.nyxchat.domain.backup.BackupReminderSettings
import com.nyx.nyxchat.domain.backup.ReminderDecision
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

internal class FixedClock(var now: Long) : StorageClock {
    override fun nowMillis(): Long = now
}

internal class FakeFreeSpace(var total: Long, var free: Long) : FreeSpaceSource {
    override fun totalBytes(): Long = total

    override fun freeBytes(): Long = free
}

/** Both settings ports in memory. */
internal class InMemoryStorageSettings :
    StorageSettings,
    BackupReminderSettings {
    var autoDelete = AutoDeletePeriod.OFF
    var dismissedAt: Long? = null
    var reminderInterval = BackupReminderInterval.MONTHLY
    var lastBackup: Long? = null
    var started: Long? = null
    var lastReminded: Long? = null
    var lastAutoDelete: Long? = null
    var outdated: Long? = null

    override fun autoDeletePeriod() = autoDelete

    override fun setAutoDeletePeriod(period: AutoDeletePeriod) {
        autoDelete = period
    }

    override fun lowSpaceDismissedAt() = dismissedAt

    override fun setLowSpaceDismissedAt(at: Long) {
        dismissedAt = at
    }

    override fun lastAutoDeleteAt() = lastAutoDelete

    override fun setLastAutoDeleteAt(at: Long) {
        lastAutoDelete = at
    }

    override fun interval() = reminderInterval

    override fun setInterval(interval: BackupReminderInterval) {
        reminderInterval = interval
    }

    override fun lastBackupAt() = lastBackup

    override fun setLastBackupAt(at: Long) {
        lastBackup = at
    }

    override fun startedAt() = started

    override fun setStartedAt(at: Long) {
        started = at
    }

    override fun lastRemindedAt() = lastReminded

    override fun setLastRemindedAt(at: Long) {
        lastReminded = at
    }

    override fun outdatedAt() = outdated

    override fun setOutdatedAt(at: Long?) {
        outdated = at
    }
}

internal class RecordingReminderNotifier : BackupReminderNotifier {
    val shown = mutableListOf<ReminderDecision>()
    var posts = true

    override fun show(decision: ReminderDecision): Boolean {
        shown += decision
        return posts
    }
}

internal class CountingScheduler : StorageWorkScheduler {
    var refreshes = 0

    override fun refresh() {
        refreshes++
    }
}

/** A session that is open or not yet; [waits] counts the calls that asked for it to open. */
internal class FakeSessionOpening(open: Boolean = true) : SessionOpenWaiting {
    private val opened = MutableStateFlow(open)
    var waits = 0
        private set

    override suspend fun waitUntilSessionOpen() {
        waits++
        opened.first { it }
    }

    fun open() {
        opened.value = true
    }
}
