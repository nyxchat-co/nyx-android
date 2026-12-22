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
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import com.nyx.nyxchat.domain.version.model.FlexibleUpdate
import com.nyx.nyxchat.domain.version.model.SoftUpdate
import com.nyx.nyxchat.domain.version.model.UpdateChannel
import com.nyx.nyxchat.domain.version.model.UpdateLevel
import com.nyx.nyxchat.domain.version.repository.UpdateChannelProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the app does with Play's FLEXIBLE update: it lists one only when Play lists a newer build
 * that allows it, follows the background download to the restart prompt, and stops waiting on a
 * Play that does not answer. Play is its own fake ([FakeAppUpdateManager]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class FlexibleUpdateRepositoryImplTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val launcher: ActivityResultLauncher<IntentSenderRequest> = mock()
    private val play = FakeAppUpdateManager(context)
    private var channel: UpdateChannel = UpdateChannel.Play
    private val torForAll = MutableStateFlow(false)
    private val route: MediatorRouteRepository = mock { on { torForAll } doReturn this@FlexibleUpdateRepositoryImplTest.torForAll }

    private fun repository(manager: AppUpdateManager = play) = FlexibleUpdateRepositoryImpl(dagger.Lazy { manager }, UpdateChannelProvider { channel }, route)

    @Test
    fun `offers the update when Play lists a newer build that allows a flexible one`() = runTest {
        play.setUpdateAvailable(NEWER_VERSION, AppUpdateType.FLEXIBLE)
        val repository = repository()

        repository.checkFlexibleUpdate(SOFT)

        assertEquals(FlexibleUpdate.Available(NEWER_VERSION), repository.flexibleUpdate.value)
    }

    @Test
    fun `offers nothing when Play lists no update`() = runTest {
        play.setUpdateNotAvailable()
        val repository = repository()

        repository.checkFlexibleUpdate(SOFT)

        assertEquals(FlexibleUpdate.None, repository.flexibleUpdate.value)
    }

    @Test
    fun `offers nothing when the listed build allows only an immediate update`() = runTest {
        play.setUpdateAvailable(NEWER_VERSION, AppUpdateType.IMMEDIATE)
        val repository = repository()

        repository.checkFlexibleUpdate(SOFT)

        assertEquals(FlexibleUpdate.None, repository.flexibleUpdate.value)
    }

    @Test
    fun `a sideloaded build or a phone with no Play offers nothing`() = runTest {
        val broken: AppUpdateManager = mock { on { appUpdateInfo } doThrow IllegalStateException("no Play") }
        val repository = repository(broken)

        repository.checkFlexibleUpdate(SOFT)

        assertEquals(FlexibleUpdate.None, repository.flexibleUpdate.value)
    }

    @Test
    fun `a Play that never answers is given up on after the timeout and offers nothing`() = runTest {
        val silent: AppUpdateManager = mock { on { appUpdateInfo } doReturn TaskCompletionSource<AppUpdateInfo>().task }
        val repository = repository(silent)

        repository.checkFlexibleUpdate(SOFT)

        assertEquals(PLAY_ASK_TIMEOUT_MS, currentTime)
        assertEquals(FlexibleUpdate.None, repository.flexibleUpdate.value)
    }

    @Test
    fun `a Play that never answers cannot start the flow`() = runTest {
        val silent: AppUpdateManager = mock { on { appUpdateInfo } doReturn TaskCompletionSource<AppUpdateInfo>().task }

        val started = repository(silent).startFlexibleUpdate(launcher)

        assertFalse(started)
        assertEquals(PLAY_ASK_TIMEOUT_MS, currentTime)
    }

    @Test
    fun `an announcement of nothing offers nothing and does not ask Play`() = runTest {
        val asked: AppUpdateManager = mock()
        val repository = repository(asked)

        repository.checkFlexibleUpdate(null)

        assertEquals(FlexibleUpdate.None, repository.flexibleUpdate.value)
        verify(asked, never()).appUpdateInfo
    }

    @Test
    fun `a channel other than Play offers the announced build without asking Play`() = runTest {
        listOf(UpdateChannel.Sideload, UpdateChannel.Store("org.fdroid.fdroid")).forEach { other ->
            channel = other
            val asked: AppUpdateManager = mock()
            val repository = repository(asked)

            repository.checkFlexibleUpdate(SOFT)

            assertEquals("$other", FlexibleUpdate.Available(ANNOUNCED_VERSION), repository.flexibleUpdate.value)
            verify(asked, never()).appUpdateInfo
        }
    }

    @Test
    fun `Tor for all chats offers the announced build without asking Play`() = runTest {
        torForAll.value = true
        val asked: AppUpdateManager = mock()
        val repository = repository(asked)

        repository.checkFlexibleUpdate(SOFT)

        assertEquals(FlexibleUpdate.Available(ANNOUNCED_VERSION), repository.flexibleUpdate.value)
        verify(asked, never()).appUpdateInfo
    }

    @Test
    fun `follows the download from consent to the restart prompt`() = runTest {
        play.setUpdateAvailable(NEWER_VERSION, AppUpdateType.FLEXIBLE)
        val repository = repository()
        repository.checkFlexibleUpdate(SOFT)

        val started = repository.startFlexibleUpdate(launcher)

        assertTrue(started)
        assertTrue("Play's consent dialog did not show", play.isConfirmationDialogVisible)
        play.userAcceptsUpdate()
        play.downloadStarts()
        assertEquals(FlexibleUpdate.Downloading(NEWER_VERSION), repository.flexibleUpdate.value)
        play.downloadCompletes()
        assertEquals(FlexibleUpdate.Downloaded(NEWER_VERSION), repository.flexibleUpdate.value)
    }

    @Test
    fun `installs the downloaded update when asked to restart`() = runTest {
        play.setUpdateAvailable(NEWER_VERSION, AppUpdateType.FLEXIBLE)
        val repository = repository()
        repository.checkFlexibleUpdate(SOFT)
        repository.startFlexibleUpdate(launcher)
        play.userAcceptsUpdate()
        play.downloadStarts()
        play.downloadCompletes()

        repository.completeUpdate()

        assertTrue("Play was not asked to install", play.isInstallSplashScreenVisible)
    }

    @Test
    fun `a failed download puts the offer back, so it can be started again`() = runTest {
        play.setUpdateAvailable(NEWER_VERSION, AppUpdateType.FLEXIBLE)
        val repository = repository()
        repository.checkFlexibleUpdate(SOFT)
        repository.startFlexibleUpdate(launcher)
        play.userAcceptsUpdate()
        play.downloadStarts()

        play.downloadFails()

        assertEquals(FlexibleUpdate.Available(NEWER_VERSION), repository.flexibleUpdate.value)
    }

    @Test
    fun `an update downloaded before this process asks shows the restart prompt`() = runTest {
        play.setUpdateAvailable(NEWER_VERSION, AppUpdateType.FLEXIBLE)
        val first = repository()
        first.checkFlexibleUpdate(SOFT)
        first.startFlexibleUpdate(launcher)
        play.userAcceptsUpdate()
        play.downloadStarts()
        play.downloadCompletes()
        val afterRestartOfTheProcess = repository()

        afterRestartOfTheProcess.checkFlexibleUpdate(SOFT)

        assertEquals(FlexibleUpdate.Downloaded(NEWER_VERSION), afterRestartOfTheProcess.flexibleUpdate.value)
    }

    @Test
    fun `a download that started before this process is followed to the restart prompt`() = runTest {
        play.setUpdateAvailable(NEWER_VERSION, AppUpdateType.FLEXIBLE)
        val first = repository()
        first.checkFlexibleUpdate(SOFT)
        first.startFlexibleUpdate(launcher)
        play.userAcceptsUpdate()
        play.downloadStarts()
        val afterRestartOfTheProcess = repository()

        afterRestartOfTheProcess.checkFlexibleUpdate(SOFT)

        assertEquals(FlexibleUpdate.Downloading(NEWER_VERSION), afterRestartOfTheProcess.flexibleUpdate.value)
        play.downloadCompletes()
        assertEquals(FlexibleUpdate.Downloaded(NEWER_VERSION), afterRestartOfTheProcess.flexibleUpdate.value)
    }

    @Test
    fun `a download the user cancels puts the offer back`() = runTest {
        play.setUpdateAvailable(NEWER_VERSION, AppUpdateType.FLEXIBLE)
        val repository = repository()
        repository.checkFlexibleUpdate(SOFT)
        repository.startFlexibleUpdate(launcher)
        play.userAcceptsUpdate()
        play.downloadStarts()

        play.userCancelsDownload()

        assertEquals(FlexibleUpdate.Available(NEWER_VERSION), repository.flexibleUpdate.value)
    }

    @Test
    fun `an installed update leaves nothing on offer`() = runTest {
        play.setUpdateAvailable(NEWER_VERSION, AppUpdateType.FLEXIBLE)
        val repository = repository()
        repository.checkFlexibleUpdate(SOFT)
        repository.startFlexibleUpdate(launcher)
        play.userAcceptsUpdate()
        play.downloadStarts()
        play.downloadCompletes()
        repository.completeUpdate()

        play.installCompletes()

        assertEquals(FlexibleUpdate.None, repository.flexibleUpdate.value)
    }

    @Test
    fun `starts nothing when Play lists no update any more`() = runTest {
        play.setUpdateNotAvailable()

        val started = repository().startFlexibleUpdate(launcher)

        assertFalse(started)
        assertFalse(play.isConfirmationDialogVisible)
    }

    private companion object {
        const val NEWER_VERSION = 99_999
        const val ANNOUNCED_VERSION = 120
        val SOFT = SoftUpdate(UpdateLevel.AVAILABLE, ANNOUNCED_VERSION.toLong())
    }
}
