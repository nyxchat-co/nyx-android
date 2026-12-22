package com.nyx.nyxchat.domain.version.repository

import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import com.nyx.nyxchat.domain.version.model.FlexibleUpdate
import com.nyx.nyxchat.domain.version.model.SoftUpdate
import kotlinx.coroutines.flow.StateFlow

/**
 * Google Play's FLEXIBLE in-app update, for a newer build that the mediator still takes. The
 * IMMEDIATE update of a refused build is [InAppUpdateRepository]'s.
 */
interface FlexibleUpdateRepository {

    /** What Play last said, and how the download of it stands. */
    val flexibleUpdate: StateFlow<FlexibleUpdate>

    /**
     * Sets [flexibleUpdate] from what the mediator announced ([soft]) and, where Play may be
     * asked, from Play:
     * - nothing announced: [FlexibleUpdate.None], and Play is not asked
     * - a channel other than Play, or Tor for all chats on: the announced build is offered as it
     *   is, and Play is not asked until the person taps Update
     * - otherwise Play is asked whether a newer build is listed and allows a flexible update, or is
     *   already downloading or downloaded. A Play that does not answer in time, or cannot be
     *   asked, leaves the state as it was.
     */
    suspend fun checkFlexibleUpdate(soft: SoftUpdate?)

    /**
     * Starts Play's flexible flow through [launcher]: Play asks for consent, then downloads in the
     * background, and [flexibleUpdate] follows the download.
     *
     * @return false when Play lists no flexible update any more or could not be asked
     */
    suspend fun startFlexibleUpdate(launcher: ActivityResultLauncher<IntentSenderRequest>): Boolean

    /** Installs the downloaded update; Play restarts the app. */
    suspend fun completeUpdate()
}

/** The newest version code whose banner the user dismissed, so the same version does not nag again. */
interface FlexibleUpdateDismissals {

    /** 0 while nothing was dismissed. */
    fun dismissedVersionCode(): Int

    fun dismiss(versionCode: Int)
}
