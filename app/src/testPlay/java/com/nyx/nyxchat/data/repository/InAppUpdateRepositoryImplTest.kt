package com.nyx.nyxchat.data.repository

import android.content.Context
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.test.core.app.ApplicationProvider
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.testing.FakeAppUpdateManager
import com.google.android.play.core.install.model.AppUpdateType
import com.nyx.nyxchat.TestNyxChatApplication
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the app asks Play for when the mediator refuses its build: the immediate update, started
 * when Play lists one for this install, and nothing when it lists none or cannot be asked. Play is
 * its own fake ([FakeAppUpdateManager]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class InAppUpdateRepositoryImplTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val launcher: ActivityResultLauncher<IntentSenderRequest> = mock()
    private val play = FakeAppUpdateManager(context)

    private fun repository(manager: AppUpdateManager = play) = InAppUpdateRepositoryImpl(dagger.Lazy { manager })

    @Test
    fun `starts the immediate flow when Play lists an update that allows it`() = runTest {
        play.setUpdateAvailable(NEWER_VERSION, AppUpdateType.IMMEDIATE)

        val started = repository().startImmediateUpdate(launcher)

        assertTrue(started)
        assertTrue("the flow was not started", play.isImmediateFlowVisible)
    }

    @Test
    fun `starts nothing when Play lists no update`() = runTest {
        play.setUpdateNotAvailable()

        val started = repository().startImmediateUpdate(launcher)

        assertFalse(started)
        assertFalse(play.isImmediateFlowVisible)
        verify(launcher, never()).launch(any())
    }

    @Test
    fun `starts nothing when the listed update cannot be immediate`() = runTest {
        // The store lists a newer build, but only a flexible update is allowed for it
        play.setUpdateAvailable(NEWER_VERSION, AppUpdateType.FLEXIBLE)

        val started = repository().startImmediateUpdate(launcher)

        assertFalse(started)
        assertFalse(play.isImmediateFlowVisible)
    }

    @Test
    fun `reads a sideloaded build or a phone with no Play as no offer`() = runTest {
        val broken: AppUpdateManager = mock { on { appUpdateInfo } doThrow IllegalStateException("no Play") }

        val started = repository(broken).startImmediateUpdate(launcher)

        assertFalse(started)
    }

    @Test
    fun `a Play that never answers is given up on after the timeout, and the store link is the way`() = runTest {
        val silent: AppUpdateManager = mock { on { appUpdateInfo } doReturn TaskCompletionSource<AppUpdateInfo>().task }

        val started = repository(silent).startImmediateUpdate(launcher)

        assertFalse(started)
        assertEquals(PLAY_ASK_TIMEOUT_MS, currentTime)
        verify(launcher, never()).launch(any())
    }

    @Test
    fun `builds nothing, and asks nobody, until the first request`() {
        var built = 0
        InAppUpdateRepositoryImpl(
            dagger.Lazy {
                built++
                play
            },
        )

        assertTrue(built == 0)
    }

    private companion object {
        const val NEWER_VERSION = 99_999
    }
}
