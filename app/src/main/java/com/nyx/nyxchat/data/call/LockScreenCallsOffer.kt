package com.nyx.nyxchat.data.call

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.provider.Settings
import com.nyx.nyxchat.domain.call.LockScreenCallsPrompt
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** OPPO, OnePlus and Realme phones run ColorOS, which drops the full-screen intent of a call ring (`docs/protocols/calls.md`, "On the device"). */
internal fun onColorOs(manufacturer: String = Build.MANUFACTURER, brand: String = Build.BRAND): Boolean = listOf("oppo", "oneplus", "realme").any { manufacturer.equals(it, ignoreCase = true) || brand.equals(it, ignoreCase = true) }

/**
 * The one-time sheet that asks a ColorOS phone to show calls on its lock screen, in one of two forms.
 *
 * After the first missed call it asks for Display over other apps. The first
 * missed call, while the permission is missing, makes the offer pending; [visible] holds it back during a call and under Do
 * Not Disturb, and [shown] records that it was put up, in the no-backup directory, so it never comes again. The pending offer is
 * kept beside that record, so a missed call that woke a process which then died still brings the sheet up at the next start.
 *
 * Once a [ringHidden] it asks for the notification switches of the phone instead, once more and with a record of its own. What is kept is
 * that it happened, with no time, caller or chat.
 */
@Singleton
class LockScreenCallsOffer internal constructor(
    private val isColorOs: () -> Boolean,
    private val canDrawOverlays: () -> Boolean,
    private val doNotDisturb: () -> Boolean,
    inCall: StateFlow<Boolean>,
    private val marker: File,
) : LockScreenCallsPrompt {
    @Inject
    constructor(@ApplicationContext context: Context, engagement: CallEngagement) : this(
        isColorOs = { onColorOs() },
        canDrawOverlays = { Settings.canDrawOverlays(context) },
        doNotDisturb = { context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL },
        inCall = engagement.isCallEngaged,
        marker = File(File(context.noBackupFilesDir, "calls"), "lock_screen_offered"),
    )

    private val pendingMarker = File(marker.parentFile, "${marker.name}_pending")
    private val pending = MutableStateFlow(pendingMarker.exists() && !marker.exists())
    private val hiddenMarker = File(marker.parentFile, "ring_hidden")
    private val switchesMarker = File(marker.parentFile, "ring_hidden_offered")
    private val _ringHidden = MutableStateFlow(hiddenMarker.exists())
    override val ringHidden: StateFlow<Boolean> = _ringHidden
    private val switchesOffered = MutableStateFlow(switchesMarker.exists())
    private val recheck = MutableStateFlow(0)
    private val _shownInProcess = MutableStateFlow(false)
    override val shownInProcess: StateFlow<Boolean> = _shownInProcess

    override val visible: Flow<Boolean> = combine(pending, _ringHidden, switchesOffered, inCall, recheck) { pending, ringHidden, switchesOffered, inCall, _ ->
        val due = if (ringHidden) !switchesOffered else pending && !canDrawOverlays()
        due && !inCall && !doNotDisturb()
    }

    override fun onHiddenRing() {
        if (record(hiddenMarker)) _ringHidden.value = true
    }

    override fun onMissedCall() {
        if (marker.exists() || !isColorOs() || canDrawOverlays()) return
        if (record(pendingMarker)) pending.value = true
    }

    override fun recheck() {
        recheck.value++
    }

    override fun shown() {
        _shownInProcess.value = true
        record(if (_ringHidden.value) switchesMarker else marker)
    }

    /** False when the phone could not store [file], as with a full disk: a sheet is not worth a crash in the middle of a ring. */
    private fun record(file: File): Boolean = try {
        file.parentFile?.mkdirs()
        file.createNewFile()
        true
    } catch (e: IOException) {
        Logger.w(TAG, "Call sheet not recorded: ${e.javaClass.simpleName}")
        false
    }

    override fun dismiss() {
        if (_ringHidden.value) switchesOffered.value = true
        pending.value = false
        pendingMarker.delete()
    }

    private companion object {
        const val TAG = "LockScreenCallsOffer"
    }
}
