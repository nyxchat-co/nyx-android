package com.nyx.nyxchat.data.push

import com.nyx.nyxchat.TestNyxChatApplication
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Pins where push's on state is read from (`docs/protocols/push.md`, "Registration"): the
 * push state, on by default, kept in the no-backup directory, which no backup and no device
 * transfer carries, and read without the PIN, the Navia store or SQLCipher, so a push entry point
 * can read it before any key is open. Whether any delivery is possible comes from the Firebase
 * availability and the connector seam. Robolectric for the push state's org.json.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class BackgroundDeliverySettingRepositoryImplTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val keystore = JcaPushKeystore()
    private val noBackupDir by lazy { File(folder.root, "no_backup") }

    private fun store(dir: File = noBackupDir) = PushStateStore(keystore) { dir }

    private val gateway = FakeUnifiedPushGateway()

    private fun repository(
        dir: File = noBackupDir,
        firebaseConfigured: Boolean = true,
        playServicesStatus: PlayServicesStatus = PlayServicesStatus.READY,
        batteryExempt: Boolean = true,
    ) = BackgroundDeliverySettingRepositoryImpl(
        availability = BackgroundDeliveryAvailability(firebaseConfigured, { batteryExempt }) { playServicesStatus },
        gateway = gateway,
        store = store(dir),
        signal = BackgroundDeliverySwitchSignal(),
        ioDispatcher = dispatcher,
    )

    private fun test(block: suspend TestScope.() -> Unit) = runTest(dispatcher) { block() }

    @Test
    fun `should report battery restriction as the opposite of the exemption probe`() = test {
        assertTrue(repository(batteryExempt = false).isBatteryRestricted())
        assertFalse(repository(batteryExempt = true).isBatteryRestricted())
    }

    @Test
    fun `should be on by default`() = test {
        assertTrue(repository().isOn())
    }

    @Test
    fun `should write nothing while the state stays at its default`() = test {
        // When
        repository().isOn()

        // Then
        assertFalse(noBackupDir.exists())
    }

    @Test
    fun `should read the on state from the push state across processes`() = test {
        // When
        store().update { it.copy(on = false, pendingUnregister = true) }

        // Then - a repository of a later process reads it
        assertFalse(repository().isOn())
    }

    @Test
    fun `should read a restored install as on`() = test {
        // Given - push was off on the handset the data came from
        store(File(folder.root, "first")).update { it.copy(on = false) }

        // Then - the no-backup directory did not travel, so the restored install starts at the default
        assertTrue(repository(File(folder.root, "restored")).isOn())
    }

    @Test
    fun `should not count a declined push app, and count Google while its update is under way`() = test {
        gateway.installed = listOf("org.ntfy")
        store().update { it.copy(declinedDistributors = setOf("org.ntfy")) }

        assertFalse(repository(playServicesStatus = PlayServicesStatus.GONE).isDeliveryPossible())
        assertTrue(repository(playServicesStatus = PlayServicesStatus.BUSY).isDeliveryPossible())
    }

    @Test
    fun `should say a push app is installed only while one that was not declined is, and follow installs and removals`() = test {
        val repository = repository()
        val seen = mutableListOf<Boolean>()
        val job = launch { repository.observeDistributorInstalled().toList(seen) }
        runCurrent()

        gateway.installed = listOf("org.ntfy")
        gateway.distributorsChanged.emit(Unit)
        runCurrent()
        gateway.installed = emptyList()
        gateway.distributorsChanged.emit(Unit)
        runCurrent()
        job.cancel()

        assertEquals(listOf(false, true, false), seen)
        store().update { it.copy(declinedDistributors = setOf("org.ntfy")) }
        gateway.installed = listOf("org.ntfy")
        assertFalse(repository().observeDistributorInstalled().first())
    }

    @Test
    fun `should say delivery is possible with Google, with a push app, and not without either`() = test {
        data class Case(val firebaseConfigured: Boolean, val playServices: PlayServicesStatus, val pushApp: Boolean, val possible: Boolean)
        listOf(
            Case(true, PlayServicesStatus.READY, pushApp = false, possible = true),
            Case(true, PlayServicesStatus.GONE, pushApp = true, possible = true),
            Case(false, PlayServicesStatus.READY, pushApp = true, possible = true),
            Case(true, PlayServicesStatus.GONE, pushApp = false, possible = false),
            Case(false, PlayServicesStatus.READY, pushApp = false, possible = false),
        ).forEach { case ->
            gateway.installed = if (case.pushApp) listOf("org.ntfy") else emptyList()
            assertEquals("$case", case.possible, repository(firebaseConfigured = case.firebaseConfigured, playServicesStatus = case.playServices).isDeliveryPossible())
        }
    }
}
