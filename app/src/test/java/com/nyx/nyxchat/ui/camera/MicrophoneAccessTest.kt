package com.nyx.nyxchat.ui.camera

import android.Manifest
import android.app.Application
import androidx.compose.material3.Text
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The in-app camera's microphone (`docs/protocols/attachments.md`, "On the device"): the line that says a
 * video records without sound follows the grant as read on resume, so a grant given in the system
 * settings hides it, and follows the recording under way, so a grant given while a silent
 * recording runs does not.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class MicrophoneAccessTest {

    private val application: Application = RuntimeEnvironment.getApplication()

    @Test
    fun `should say nothing about sound before the microphone was refused`() {
        assertFalse(MicrophoneAccess(granted = false).recordsWithoutSound)
        assertFalse(MicrophoneAccess(granted = true).recordsWithoutSound)
    }

    @Test
    fun `should say a video records without sound once the microphone is refused`() {
        val access = MicrophoneAccess(granted = false)

        access.onPermissionResult(false)

        assertTrue(access.recordsWithoutSound)
    }

    @Test
    fun `should record with sound and say nothing once the grant is read granted as the recording starts`() {
        val access = MicrophoneAccess(granted = false)
        access.onPermissionResult(false)

        assertTrue(access.onRecordingStart(grantedNow = true))

        assertFalse(access.recordsWithoutSound)
    }

    @Test
    fun `should keep saying a silent recording has no sound when the microphone is granted meanwhile`() {
        val access = MicrophoneAccess(granted = false)
        access.onPermissionResult(false)
        assertFalse(access.onRecordingStart(grantedNow = false))

        access.onPermissionResult(true)
        assertTrue(access.recordsWithoutSound)

        access.onRecordingEnd()
        assertFalse(access.recordsWithoutSound)
    }

    @Test
    fun `should hide the line once the microphone is granted outside the app and the screen resumes`() {
        shadowOf(application).denyPermissions(Manifest.permission.RECORD_AUDIO)
        lateinit var access: MicrophoneAccess
        ComposeSemanticsHost {
            access = rememberMicrophoneAccess()
            if (access.recordsWithoutSound) Text(WITHOUT_SOUND)
        }.use { host ->
            access.onPermissionResult(false)
            host.settle()
            assertTrue(host.hasText(WITHOUT_SOUND))

            shadowOf(application).grantPermissions(Manifest.permission.RECORD_AUDIO)
            host.pauseAndResume()

            assertFalse(host.hasText(WITHOUT_SOUND))
            assertTrue(access.granted)
        }
    }

    private companion object {
        const val WITHOUT_SOUND = "Recording without sound"
    }
}
