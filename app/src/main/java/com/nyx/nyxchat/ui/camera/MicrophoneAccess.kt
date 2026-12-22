package com.nyx.nyxchat.ui.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect

/**
 * The in-app camera's microphone (`docs/protocols/attachments.md`, "On the device"): whether RECORD_AUDIO is
 * granted, whether the user refused it, and whether the recording under way has sound, so that
 * what the screen says about sound is what is recorded.
 *
 * The grant is read again whenever the screen resumes ([onPermissionChecked]), since one given in
 * the system settings does not restart the process, and once more when a recording starts
 * ([onRecordingStart]): that one reading decides both the recording's sound and the line. While a
 * recording is under way the line follows that recording, so a grant given meanwhile does not hide
 * it for a recording that stays silent.
 */
@Stable
class MicrophoneAccess(granted: Boolean, refused: Boolean = false) {
    /** RECORD_AUDIO is granted, as last read. */
    var granted: Boolean by mutableStateOf(granted)
        private set

    /** The user refused the microphone when asked; cleared once it is granted. */
    var refused: Boolean by mutableStateOf(refused)
        private set

    /** Whether the recording under way has sound; null while nothing records. */
    private var recordingWithSound: Boolean? by mutableStateOf(null)

    /** Whether the screen says the video records without sound. */
    val recordsWithoutSound: Boolean
        get() = recordingWithSound?.not() ?: (!granted && refused)

    /** The answer to the in-app request. */
    fun onPermissionResult(granted: Boolean) {
        this.granted = granted
        refused = !granted
    }

    /** The grant as read now, outside the in-app request: on resume, or as a recording starts. */
    fun onPermissionChecked(granted: Boolean) {
        this.granted = granted
        if (granted) refused = false
    }

    /** A recording starts with the grant as read now ([grantedNow]); returns whether it records sound. */
    fun onRecordingStart(grantedNow: Boolean): Boolean {
        onPermissionChecked(grantedNow)
        recordingWithSound = grantedNow
        return grantedNow
    }

    /** The recording ended, kept or not: the line follows the grant again. */
    fun onRecordingEnd() {
        recordingWithSound = null
    }
}

/** The camera's [MicrophoneAccess], its refusal kept across a recreation and its grant read again on every resume. */
@Composable
fun rememberMicrophoneAccess(): MicrophoneAccess {
    val context = LocalContext.current
    val saver = remember(context) {
        Saver<MicrophoneAccess, Boolean>(
            save = { it.refused },
            restore = { refused -> MicrophoneAccess(hasAudioPermission(context), refused) },
        )
    }
    val access = rememberSaveable(saver = saver) { MicrophoneAccess(hasAudioPermission(context)) }
    LifecycleResumeEffect(access, context) {
        access.onPermissionChecked(hasAudioPermission(context))
        onPauseOrDispose { }
    }
    return access
}

/** Whether RECORD_AUDIO is granted now. */
internal fun hasAudioPermission(context: Context): Boolean = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
