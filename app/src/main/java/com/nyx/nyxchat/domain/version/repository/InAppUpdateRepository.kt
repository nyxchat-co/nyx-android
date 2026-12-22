package com.nyx.nyxchat.domain.version.repository

import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest

/**
 * Google Play's IMMEDIATE in-app update, for the build the mediator refuses (`update_required`).
 */
interface InAppUpdateRepository {

    /**
     * Starts Play's immediate update flow through [launcher], or resumes one that is already
     * running (Play reports it as developer-triggered and in progress). Asks Play, so it contacts
     * Google; it is called only once the mediator has refused the build, past the PIN.
     *
     * @return true when the flow was started or resumed, and the launcher's result says how it
     *   ended; false when Play offers no immediate update for this install (a sideloaded build, a
     *   device with no Play, no newer build in the listing yet) or could not be asked
     */
    suspend fun startImmediateUpdate(launcher: ActivityResultLauncher<IntentSenderRequest>): Boolean
}
