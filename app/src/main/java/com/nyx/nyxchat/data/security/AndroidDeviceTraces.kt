package com.nyx.nyxchat.data.security

import android.app.ActivityManager
import android.app.NotificationManager
import android.app.job.JobScheduler
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Build
import androidx.annotation.RequiresApi
import com.nyx.nyxchat.data.push.UnifiedPushGateway
import com.nyx.nyxchat.domain.message.schedule.ScheduledSendAlarm
import com.nyx.nyxchat.domain.reminder.ReminderWipe
import com.nyx.nyxchat.domain.security.AppLockAlarm
import com.nyx.nyxchat.domain.security.DeviceTraces
import com.nyx.nyxchat.domain.security.PresenceAlarm
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [DeviceTraces] over the system services. [clear] cancels every notification and every scheduled
 * job, the lock alarm, the presence alarm, the scheduled send's exact alarm and the note reminders' alarms, releases every document grant the app
 * holds, takes this install out of the UnifiedPush app it registered with, and, from API 33, asks
 * the system to revoke the runtime permissions that are granted.
 *
 * The push app keeps a registration of Nyx outside the app's own files, which the wipe cannot
 * reach; [UnifiedPushGateway.unregisterQuietly] is a local broadcast to it and Nyx makes no network
 * call. The push app may tell its own server, as it does when any app unregisters. The mediator's
 * row stays, as FCM's does: the erase never logs out.
 *
 * Jobs are cancelled through [JobScheduler] and not through WorkManager, which is not started for
 * this: its database lives under `noBackupFilesDir`, which the wipe empties, and a WorkManager that
 * starts here would register its enqueued work with [JobScheduler] again. The scheduled send's
 * fallback job is one of the jobs [JobScheduler] cancels, so only its exact alarm is cancelled
 * apart ([ScheduledSendAlarm.cancelExactAlarm]). The revocation of
 * permissions is applied by the system when the app's process ends, which is the restart; below
 * API 33 an app cannot revoke its own permissions. Every step is tried on its own and nothing is
 * logged, as [DeviceTraces] says.
 */
@Singleton
class AndroidDeviceTraces
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val appLockAlarm: AppLockAlarm,
    private val presenceAlarm: PresenceAlarm,
    private val scheduledSendAlarm: ScheduledSendAlarm,
    private val reminders: ReminderWipe,
    private val unifiedPushGateway: UnifiedPushGateway,
) : DeviceTraces {
    override fun clear() {
        silently { context.getSystemService(NotificationManager::class.java)?.cancelAll() }
        silently { context.getSystemService(JobScheduler::class.java)?.cancelAll() }
        silently { appLockAlarm.cancel() }
        silently { presenceAlarm.cancel() }
        // The scheduled send's alarm: its rows went with the database, and no alarm may outlive them.
        // Its fallback job went with the jobs above; cancelling it through WorkManager would start WorkManager
        silently { scheduledSendAlarm.cancelExactAlarm() }
        // The reminders' alarms: their notes go with the database, and no alarm may outlive them
        silently { reminders.cancelAll() }
        silently { releaseDocumentGrants() }
        // Before the wipe deletes the connector's database, which says who the distributor is
        silently { unifiedPushGateway.unregisterQuietly() }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            silently { Api33.revokeGrantedRuntimePermissions(context) }
        }
    }

    override fun clearAppData(): Boolean = try {
        context.getSystemService(ActivityManager::class.java)?.clearApplicationUserData() == true
    } catch (e: Exception) {
        false
    }

    private fun releaseDocumentGrants() {
        val resolver = context.contentResolver
        resolver.persistedUriPermissions.forEach { grant ->
            silently {
                val flags = (if (grant.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                    (if (grant.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
                resolver.releasePersistableUriPermission(grant.uri, flags)
            }
        }
    }

    private inline fun silently(step: () -> Unit) {
        try {
            step()
        } catch (e: Exception) {
            // Nothing is logged: the erase leaves no sign of itself
        }
    }

    /** Runtime-permission calls, in a class of their own so API 26-32 never loads them. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private object Api33 {
        fun revokeGrantedRuntimePermissions(context: Context) {
            val packages = context.packageManager
            val info = packages.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
            val requested = info.requestedPermissions ?: return
            val flags = info.requestedPermissionsFlags ?: return
            val granted = requested.filterIndexed { index, name ->
                flags.getOrElse(index) { 0 } and android.content.pm.PackageInfo.REQUESTED_PERMISSION_GRANTED != 0 && isRuntime(packages, name)
            }
            if (granted.isNotEmpty()) context.revokeSelfPermissionsOnKill(granted)
        }

        private fun isRuntime(packages: PackageManager, name: String): Boolean = try {
            packages.getPermissionInfo(name, 0).protection == PermissionInfo.PROTECTION_DANGEROUS
        } catch (e: PackageManager.NameNotFoundException) {
            false
        }
    }
}
