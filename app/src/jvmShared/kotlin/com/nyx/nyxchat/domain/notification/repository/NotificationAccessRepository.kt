package com.nyx.nyxchat.domain.notification.repository

import com.nyx.nyxchat.domain.notification.model.NotificationAccess

/**
 * What Android lets the app show, and whether the app has asked for the notification permission.
 *
 * Nothing here opens a Navia or SQLCipher key. The record of the request lives in the no-backup
 * directory, so a restored or transferred install asks again.
 */
interface NotificationAccessRepository {
    /** The runtime notification permission exists on this API level (33+) and is not granted yet. */
    suspend fun isPermissionRequestNeeded(): Boolean

    /** This install has shown the notification permission dialog before. */
    suspend fun wasPermissionRequested(): Boolean

    /** Records that this install has shown the notification permission dialog. */
    suspend fun markPermissionRequested()

    /** What Android lets the app show right now. */
    suspend fun getAccess(): NotificationAccess
}
