package com.nyx.nyxchat.ui.login

import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.qr.RenderQrCodeUseCase
import com.nyx.nyxchat.ui.backup.BackupWriteRun
import com.nyx.nyxchat.ui.backup.RecordingForeground
import com.nyx.nyxchat.ui.transfer.FakeSocketHold
import com.nyx.nyxchat.ui.transfer.SendTransferRun
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.mock

/**
 * The login screen builds [ResumeWorkViewModel] before the PIN, while the key gate is closed. The
 * runs it reads hold the use cases that open the encrypted database, so they must take them lazily:
 * a gated dependency built here would crash the screen with a closed-gate error.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ResumeWorkViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val built = mutableListOf<String>()

    /** A dependency that stands for something behind the key gate: building it is recorded and throws. */
    private fun <T : Any> gated(name: String) = dagger.Lazy<T> {
        built += name
        error("Key gate closed: $name")
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `the login screen reads the transfer and backup runs with the key gate closed and builds nothing behind it`() {
        val appScope = CoroutineScope(SupervisorJob() + dispatcher)
        val transfer = SendTransferRun(
            gated("TransferSessions"),
            gated("SendTransferArchiveUseCase"),
            gated("CloseOpenWhistlesUseCase"),
            gated("RetireDeviceUseCase"),
            mock<RenderQrCodeUseCase>(),
            FakeSocketHold(),
            BackupWorkHold(),
            appScope,
            dispatcher,
        )
        val backup = BackupWriteRun(gated("CreateBackupUseCase"), RecordingForeground(), BackupWorkHold(), appScope)

        val route = ResumeWorkViewModel(transfer, backup).routeToResume()

        assertNull(route)
        assertEquals(emptyList<String>(), built)
    }

    @Test
    fun `stopping all running work with no run started builds nothing behind the key gate`() = runTest {
        val appScope = CoroutineScope(SupervisorJob() + dispatcher)
        val hold = BackupWorkHold()
        SendTransferRun(
            gated("TransferSessions"),
            gated("SendTransferArchiveUseCase"),
            gated("CloseOpenWhistlesUseCase"),
            gated("RetireDeviceUseCase"),
            mock<RenderQrCodeUseCase>(),
            FakeSocketHold(),
            hold,
            appScope,
            dispatcher,
        )
        BackupWriteRun(gated("CreateBackupUseCase"), RecordingForeground(), hold, appScope)

        hold.stopAll()

        assertEquals(emptyList<String>(), built)
    }
}
