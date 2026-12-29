package com.nyx.nyxchat.data.notification

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.os.Build
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.notification.model.NotificationAccess
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * Pins the platform side of the POST_NOTIFICATIONS flow and of what Settings says about
 * notifications (`docs/protocols/push.md`, "Registration"): the runtime permission exists from API 33, the
 * record that the dialog was shown lives in the no-backup directory, and the full-screen offer
 * appears only on API 34+ for an app that asks for full-screen intents and is not allowed them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class NotificationAccessRepositoryImplTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val context: Application = RuntimeEnvironment.getApplication()
    private val dispatcher = StandardTestDispatcher()
    private val noBackupDir by lazy { File(folder.root, "no_backup") }

    private fun repository(
        dir: File = noBackupDir,
        declaresFullScreenIntent: Boolean = false,
        canUseFullScreenIntent: Boolean = true,
        colorOs: Boolean = false,
        canDrawOverlays: Boolean = false,
        ringHidden: Boolean = false,
    ) = NotificationAccessRepositoryImpl(
        context = context,
        ioDispatcher = dispatcher,
        declaresFullScreenIntent = { declaresFullScreenIntent },
        canUseFullScreenIntent = { canUseFullScreenIntent },
        isColorOs = { colorOs },
        canDrawOverlays = { canDrawOverlays },
        ringHidden = { ringHidden },
        noBackupDir = { dir },
    )

    private fun test(block: suspend TestScope.() -> Unit) = runTest(dispatcher) { block() }

    @Test
    @Config(sdk = [Build.VERSION_CODES.VANILLA_ICE_CREAM])
    fun `should offer showing calls on the lock screen only on ColorOS, without the overlay permission or after a hidden ring`() = test {
        // Given
        val offered = listOf(
            repository(colorOs = true, canDrawOverlays = false),
            repository(colorOs = true, canDrawOverlays = true),
            repository(colorOs = true, canDrawOverlays = true, ringHidden = true),
            repository(colorOs = false, canDrawOverlays = false),
        ).map { it.getAccess().lockScreenCallsBlocked }

        // Then
        assertEquals(listOf(true, false, true, false), offered)
        assertEquals(listOf(true, false), listOf(repository(colorOs = true), repository(colorOs = false)).map { it.getAccess().onColorOs })
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.VANILLA_ICE_CREAM])
    fun `should need the request on API 33 and later until the user allows notifications`() = test {
        // Given
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertTrue(repository().isPermissionRequestNeeded())

        // When
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        // Then
        assertFalse(repository().isPermissionRequestNeeded())
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.R])
    fun `should need no request below API 33`() = test {
        assertFalse(repository().isPermissionRequestNeeded())
    }

    @Test
    fun `should remember the request across processes, in the no-backup directory`() = test {
        // Given
        assertFalse(repository().wasPermissionRequested())

        // When
        repository().markPermissionRequested()

        // Then
        assertTrue(repository().wasPermissionRequested())
        val written = noBackupDir.walkTopDown().filter { it.isFile }.toList()
        assertEquals(listOf(File(noBackupDir, "notifications/post_notifications_requested")), written)
    }

    @Test
    fun `should write nothing until the request is recorded`() = test {
        // When
        repository().wasPermissionRequested()
        repository().isPermissionRequestNeeded()
        repository().getAccess()

        // Then
        assertFalse(noBackupDir.exists())
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.VANILLA_ICE_CREAM])
    fun `should report notifications off without the permission`() = test {
        // Given
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)

        // Then
        assertEquals(NotificationAccess(notificationsEnabled = false, fullScreenIntentBlocked = false), repository().getAccess())
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.VANILLA_ICE_CREAM])
    fun `should report notifications on with the permission`() = test {
        // Given
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        // Then
        assertTrue(repository().getAccess().notificationsEnabled)
    }

    @Test
    fun `should report notifications off while the user has them blocked`() = test {
        // Given
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(context.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)

        // Then
        assertFalse(repository().getAccess().notificationsEnabled)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.VANILLA_ICE_CREAM])
    fun `should offer the full-screen setting when the app asks for full-screen intents and may not use them`() = test {
        assertTrue(repository(declaresFullScreenIntent = true, canUseFullScreenIntent = false).getAccess().fullScreenIntentBlocked)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.VANILLA_ICE_CREAM])
    fun `should not offer the full-screen setting when full-screen intents are allowed`() = test {
        assertFalse(repository(declaresFullScreenIntent = true, canUseFullScreenIntent = true).getAccess().fullScreenIntentBlocked)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.VANILLA_ICE_CREAM])
    fun `should not offer the full-screen setting to an app that asks for no full-screen intents`() = test {
        assertFalse(repository(declaresFullScreenIntent = false, canUseFullScreenIntent = false).getAccess().fullScreenIntentBlocked)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.R])
    fun `should not offer the full-screen setting below API 34`() = test {
        assertFalse(repository(declaresFullScreenIntent = true, canUseFullScreenIntent = false).getAccess().fullScreenIntentBlocked)
    }
}
