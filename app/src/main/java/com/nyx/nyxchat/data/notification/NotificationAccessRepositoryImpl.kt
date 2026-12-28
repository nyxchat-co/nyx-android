package com.nyx.nyxchat.data.notification

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.nyx.nyxchat.data.call.onColorOs
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.call.LockScreenCallsPrompt
import com.nyx.nyxchat.domain.notification.model.NotificationAccess
import com.nyx.nyxchat.domain.notification.repository.NotificationAccessRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

/**
 * [NotificationAccessRepository] over the platform's permission and notification state and a
 * marker file in `noBackupFilesDir/notifications/`.
 *
 * The marker records that this install showed the notification permission dialog. No backup and
 * no device transfer carries the no-backup directory, so a restored install asks again; reading it
 * needs no key. Constructing this class touches no file and asks the platform nothing.
 */
class NotificationAccessRepositoryImpl internal constructor(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher,
    private val declaresFullScreenIntent: () -> Boolean,
    private val canUseFullScreenIntent: () -> Boolean,
    private val isColorOs: () -> Boolean,
    private val canDrawOverlays: () -> Boolean,
    private val ringHidden: () -> Boolean,
    noBackupDir: () -> File,
) : NotificationAccessRepository {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        lockScreenCalls: LockScreenCallsPrompt,
    ) : this(
        context = context,
        ioDispatcher = ioDispatcher,
        declaresFullScreenIntent = { context.declaresPermission(USE_FULL_SCREEN_INTENT) },
        canUseFullScreenIntent = { context.canUseFullScreenIntent() },
        isColorOs = { onColorOs() },
        canDrawOverlays = { Settings.canDrawOverlays(context) },
        ringHidden = { lockScreenCalls.ringHidden.value },
        noBackupDir = { context.noBackupFilesDir },
    )

    private val requestedMarker: File by lazy { File(File(noBackupDir(), NOTIFICATIONS_DIRECTORY), REQUESTED_MARKER) }

    override suspend fun isPermissionRequestNeeded(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        !hasNotificationPermission()

    override suspend fun wasPermissionRequested(): Boolean = withContext(ioDispatcher) { requestedMarker.isFile }

    override suspend fun markPermissionRequested() {
        withContext(ioDispatcher) {
            requestedMarker.parentFile?.mkdirs()
            requestedMarker.createNewFile()
        }
    }

    /** On [ioDispatcher]: the full-screen check reads the app's package info from the package manager. */
    override suspend fun getAccess(): NotificationAccess = withContext(ioDispatcher) {
        NotificationAccess(
            notificationsEnabled = hasNotificationPermission() && NotificationManagerCompat.from(context).areNotificationsEnabled(),
            fullScreenIntentBlocked = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                declaresFullScreenIntent() &&
                !canUseFullScreenIntent(),
            lockScreenCallsBlocked = isColorOs() && (ringHidden() || !canDrawOverlays()),
            ringHidden = ringHidden(),
            onColorOs = isColorOs(),
        )
    }

    private fun hasNotificationPermission(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    } else {
        true
    }

    private companion object {
        const val NOTIFICATIONS_DIRECTORY = "notifications"
        const val REQUESTED_MARKER = "post_notifications_requested"

        /** `Manifest.permission.USE_FULL_SCREEN_INTENT`, named here because the constant is API 29+. */
        const val USE_FULL_SCREEN_INTENT = "android.permission.USE_FULL_SCREEN_INTENT"
    }
}

/** Whether the app's manifest asks for [permission]. */
private fun Context.declaresPermission(permission: String): Boolean = try {
    packageManager.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty().contains(permission)
} catch (e: PackageManager.NameNotFoundException) {
    false
}

/** Whether Android lets the app's notifications use full-screen intents; always true below API 34. */
private fun Context.canUseFullScreenIntent(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
    getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() ?: false
} else {
    true
}
