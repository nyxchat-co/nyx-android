package com.nyx.nyxchat

import androidx.media3.common.util.UnstableApi
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.media.Media3LogsTest
import com.nyx.nyxchat.data.attachments.view.AttachmentImageComponents
import com.nyx.nyxchat.data.diag.CrashSlot
import com.nyx.nyxchat.data.diag.DiagStore
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.localization.LocaleManager
import com.nyx.nyxchat.data.security.SecurityManager
import com.nyx.nyxchat.data.websocket.WebSocketLivenessMonitor
import com.nyx.nyxchat.domain.devices.OwedHistory
import com.nyx.nyxchat.domain.message.schedule.ScheduledSendCoordinator
import com.nyx.nyxchat.domain.reminder.ReminderCoordinator
import com.nyx.nyxchat.domain.security.PresenceCheck
import com.nyx.nyxchat.ui.notification.NotificationChannelRegistry
import com.nyx.nyxchat.ui.security.AppLockObserver
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.util.Collections
import androidx.media3.common.util.Log as Media3Log

/**
 * `NyxApplicationBase.onCreate` in the isolated image decoder's process (`docs/protocols/attachments.md`, "On the device"). Android
 * creates the `Application` there too, in a process with no files, no Keystore and no network,
 * where loading SQLCipher or building any of the injected services would throw. There `onCreate`
 * returns before it loads a library or resolves an injected field; in the app's own process it
 * loads SQLCipher's library first and then resolves the fields it starts, which shows the probes
 * below see what they claim to. There it also empties attachments' `tmp/` at once, the plaintext a
 * crash or a kill left (`docs/protocols/attachments.md`, "On the device"), reading no row. In both it hands Media3's log lines
 * to `Media3Logs`, so that none names a picked video's URI.
 *
 * Each injected field is a Lazy that records its resolution, and `loadLibrary` records the load,
 * since Robolectric turns `System.loadLibrary` into a no-op. Hilt is not in play, the fields are set by
 * hand; that every field is a Lazy is `ApplicationInjectionTest`'s.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class IsolatedProcessStartTest {

    private companion object {
        const val WAIT_MS = 10_000L
    }

    @get:Rule
    val noBackup = TemporaryFolder()

    /** Library loads and field resolutions, in order. */
    private val events: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** A recording a crash left in `tmp/`. */
    private val leftover by lazy { File(noBackup.newFolder("tmp"), "voice.m4a").apply { writeText("plaintext") } }

    private lateinit var isolatedBefore: () -> Boolean
    private lateinit var loadLibraryBefore: (String) -> Unit

    @Before
    fun setUp() {
        isolatedBefore = NyxApplicationBase.isIsolatedProcess
        loadLibraryBefore = NyxApplicationBase.loadLibrary
        NyxApplicationBase.loadLibrary = { name -> events += "library $name" }
    }

    @After
    fun tearDown() {
        NyxApplicationBase.isIsolatedProcess = isolatedBefore
        NyxApplicationBase.loadLibrary = loadLibraryBefore
        Media3LogsTest.restoreMedia3Logging()
    }

    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    @Test
    fun `in either process onCreate keeps the source a Media3 error names out of logcat`() {
        for (isolated in listOf(true, false)) {
            // Given - Media3 as a process starts with it, logging every stack trace
            Media3LogsTest.restoreMedia3Logging()
            NyxApplicationBase.isIsolatedProcess = { isolated }
            val application = application()

            // When
            application.onCreate()
            ShadowLog.clear()
            Media3Log.e("ExoPlayerImplInternal", "Playback error", IllegalStateException("Could not open file descriptor for: ${Media3LogsTest.PICKED_URI}"))

            // Then - its tag and the exception's type, with no stack trace and nothing of the URI
            val lines = ShadowLog.getLogsForTag("ExoPlayerImplInternal")
            assertEquals("isolated: $isolated", listOf("IllegalStateException"), lines.map { it.msg })
            assertTrue("isolated: $isolated", lines.all { it.throwable == null })
            assertTrue("isolated: $isolated", ShadowLog.getLogs().none { it.msg.contains(Media3LogsTest.PICKED_URI) })
        }
    }

    @Test
    fun `in the isolated decoder's process onCreate loads no library and resolves no field`() {
        // Given
        NyxApplicationBase.isIsolatedProcess = { true }
        val application = application()
        assertTrue(leftover.isFile)

        // When
        application.onCreate()

        // Then - and so it starts nothing that touches a file either
        assertEquals(emptyList<String>(), events.toList())
        assertTrue(leftover.isFile)
    }

    @Test
    fun `in the app's own process onCreate loads SQLCipher's library before it resolves the fields it starts`() {
        // Given
        NyxApplicationBase.isIsolatedProcess = { false }
        val application = application()

        // When
        application.onCreate()

        // Then
        assertEquals(
            listOf(
                "library sqlcipher",
                "crashSlot",
                "userPreferences",
                "localeManager",
                "notificationChannelRegistry",
                "presenceCheck",
                "appLockObserver",
                "webSocketLivenessMonitor",
                "diagStore",
                "scheduledSendCoordinator",
                "reminderCoordinator",
                "owedHistory",
                "attachmentFiles",
                "securityManager",
            ),
            events.toList(),
        )
    }

    @Test
    fun `in the app's own process onCreate empties what a crash left in tmp, reading no row`() {
        // Given - a recording's plaintext left by a crash, before any PIN
        NyxApplicationBase.isIsolatedProcess = { false }
        val application = application()
        assertTrue(leftover.isFile)

        // When
        application.onCreate()

        // Then - it goes, in the background, and no attachment row is read for it
        val deadline = System.currentTimeMillis() + WAIT_MS
        while (leftover.exists() && System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertFalse(leftover.exists())
        assertTrue("tmp itself stays", File(noBackup.root, "tmp").isDirectory)
        assertFalse(events.contains("attachment rows"))
    }

    /** A NyxApplicationBase whose injected fields are recording Lazies, as Hilt would leave them. */
    private fun application(): NyxApplicationBase = object : NyxApplicationBase() {}.apply {
        securityManager = recorded("securityManager", mock<SecurityManager>())
        localeManager = recorded("localeManager", mock<LocaleManager>())
        userPreferences = recorded("userPreferences", mock<UserPreferences>())
        presenceCheck = recorded("presenceCheck", mock<PresenceCheck>())
        appLockObserver = recorded("appLockObserver", mock<AppLockObserver>())
        webSocketLivenessMonitor = recorded("webSocketLivenessMonitor", mock<WebSocketLivenessMonitor>())
        scheduledSendCoordinator = recorded("scheduledSendCoordinator", mock<ScheduledSendCoordinator>())
        reminderCoordinator = recorded("reminderCoordinator", mock<ReminderCoordinator>())
        owedHistory = recorded("owedHistory", mock<OwedHistory>())
        notificationChannelRegistry = recorded("notificationChannelRegistry", mock<NotificationChannelRegistry>())
        crashSlot = recorded("crashSlot", mock<CrashSlot>())
        diagStore = recorded("diagStore", mock<DiagStore>())
        attachmentImages = recorded("attachmentImages", mock<AttachmentImageComponents>())
        attachmentFiles = recorded("attachmentFiles", AttachmentFileStore({ emptyList<String>().also { events += "attachment rows" } }, Dispatchers.IO, { noBackup.root }))
    }

    private fun <T : Any> recorded(name: String, value: T) = dagger.Lazy {
        events += name
        value
    }
}
