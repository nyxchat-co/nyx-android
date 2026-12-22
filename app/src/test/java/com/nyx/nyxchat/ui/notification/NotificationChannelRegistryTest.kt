package com.nyx.nyxchat.ui.notification

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.media.AudioAttributes
import android.os.Build
import android.service.notification.NotificationListenerService
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Pins the one channel registry of `docs/protocols/push.md`, "What a woken app does", which the message, call and
 * transfer notifications of all three designs post on. A channel's importance and sound belong to
 * the user once it exists, so what the app creates first is what most installs keep.
 *
 * The lock-screen visibility is pinned on what each channel's builder puts on a notification: the
 * platform ignores one that an app sets on a channel, so the registry leaves the channel's own at
 * the system default.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class NotificationChannelRegistryTest {

    private val context: Application = RuntimeEnvironment.getApplication()
    private val manager: NotificationManager = context.getSystemService(NotificationManager::class.java)

    @After
    fun tearDown() {
        // The language picked in the app is static in AppCompat below API 33.
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())
    }

    @Test
    fun `should register the ten channels of the registry and no other`() {
        // When
        registry().register()

        // Then
        assertEquals(
            setOf("messages", "calls_incoming", "calls_incoming_silent", "calls_ongoing", "calls_missed", "transfers", "wake_connection", "backup_reminder", "presence_reminder", "reminders"),
            manager.notificationChannels.map { it.id }.toSet(),
        )
    }

    @Test
    fun `should give each channel the importance of the registry`() {
        // When
        registry().register()

        // Then
        assertEquals(
            mapOf(
                "messages" to NotificationManager.IMPORTANCE_DEFAULT,
                "calls_incoming" to NotificationManager.IMPORTANCE_HIGH,
                "calls_incoming_silent" to NotificationManager.IMPORTANCE_HIGH,
                "calls_ongoing" to NotificationManager.IMPORTANCE_LOW,
                "calls_missed" to NotificationManager.IMPORTANCE_DEFAULT,
                "transfers" to NotificationManager.IMPORTANCE_LOW,
                "wake_connection" to NotificationManager.IMPORTANCE_LOW,
                "backup_reminder" to NotificationManager.IMPORTANCE_LOW,
                "presence_reminder" to NotificationManager.IMPORTANCE_DEFAULT,
                "reminders" to NotificationManager.IMPORTANCE_DEFAULT,
            ),
            manager.notificationChannels.associate { it.id to it.importance },
        )
    }

    @Test
    fun `should show messages and calls on the lock screen and keep transfers off it`() {
        // When - one notification built for each channel
        val built = NotificationChannelSpec.entries.associate { spec ->
            spec.id to spec.builder(context).setSmallIcon(R.drawable.logo).build()
        }

        // Then - every text on the first four is fixed, and a transfer says nothing on the lock screen
        assertEquals(
            mapOf(
                "messages" to Notification.VISIBILITY_PUBLIC,
                "calls_incoming" to Notification.VISIBILITY_PUBLIC,
                "calls_incoming_silent" to Notification.VISIBILITY_PUBLIC,
                "calls_ongoing" to Notification.VISIBILITY_PUBLIC,
                "calls_missed" to Notification.VISIBILITY_PUBLIC,
                "transfers" to Notification.VISIBILITY_SECRET,
                "wake_connection" to Notification.VISIBILITY_SECRET,
                "backup_reminder" to Notification.VISIBILITY_PRIVATE,
                "presence_reminder" to Notification.VISIBILITY_PRIVATE,
                "reminders" to Notification.VISIBILITY_PRIVATE,
            ),
            built.mapValues { (_, notification) -> notification.visibility },
        )
        assertEquals(built.keys.toList(), built.values.map { it.channelId })
    }

    @Test
    fun `should leave each channel's own lock-screen visibility to the system`() {
        // When
        registry().register()

        // Then - the platform resets what an app sets there, so the registry sets nothing
        assertEquals(
            setOf(NotificationListenerService.Ranking.VISIBILITY_NO_OVERRIDE),
            manager.notificationChannels.map { it.lockscreenVisibility }.toSet(),
        )
    }

    @Test
    fun `should ring with the ringtone on the incoming call channel`() {
        // When
        registry().register()

        // Then
        val incoming = channel("calls_incoming")
        assertNotNull("the incoming call channel has no sound", incoming.sound)
        assertEquals(AudioAttributes.USAGE_NOTIFICATION_RINGTONE, incoming.audioAttributes.usage)
        assertTrue("the incoming call channel does not vibrate", incoming.shouldVibrate())
    }

    @Test
    fun `should keep the silent incoming call channel without sound or vibration`() {
        // When
        registry().register()

        // Then
        val silent = channel("calls_incoming_silent")
        assertNull(silent.sound)
        assertTrue(!silent.shouldVibrate())
    }

    @Test
    fun `should keep the ongoing call and transfer channels silent and off the launcher badge`() {
        // When
        registry().register()

        // Then
        listOf("calls_ongoing", "transfers").forEach { id ->
            assertNull("$id has a sound", channel(id).sound)
            assertTrue("$id shows a badge", !channel(id).canShowBadge())
        }
    }

    @Test
    fun `should name every channel with its fixed string`() {
        // When
        registry().register()

        // Then
        assertEquals(
            mapOf(
                "messages" to "Messages",
                "calls_incoming" to "Incoming calls",
                "calls_incoming_silent" to "Incoming calls (silent)",
                "calls_ongoing" to "Ongoing calls",
                "calls_missed" to "Missed calls",
                "transfers" to "Attachment transfers",
                "wake_connection" to "Staying connected",
                "backup_reminder" to "Backup reminders",
                "presence_reminder" to "Reminders",
                "reminders" to "Note reminders",
            ),
            manager.notificationChannels.associate { it.id to it.name.toString() },
        )
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.R])
    fun `should name the channels in the language picked in Nyx below API 33`() {
        // Given - the system speaks English, and the saved choice of Srpski was applied at process start
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("sr"))

        // When
        registry().register()

        // Then
        assertEquals(
            mapOf(
                "messages" to "Poruke",
                "calls_incoming" to "Dolazni pozivi",
                "calls_incoming_silent" to "Dolazni pozivi (bez zvuka)",
                "calls_ongoing" to "Pozivi u toku",
                "calls_missed" to "Propušteni pozivi",
                "transfers" to "Prenos priloga",
                "wake_connection" to "Povezanost je održana",
                "backup_reminder" to "Podsetnici za rezervnu kopiju",
                "presence_reminder" to "Podsetnici",
                "reminders" to "Podsetnici za beleške",
            ),
            manager.notificationChannels.associate { it.id to it.name.toString() },
        )
    }

    @Test
    fun `should keep one channel per id when it registers again at the next process start`() {
        // When
        registry().register()
        registry().register()

        // Then
        assertEquals(10, manager.notificationChannels.size)
    }

    private fun registry() = NotificationChannelRegistry(context, AppLanguageStrings(context))

    private fun channel(id: String): NotificationChannel = checkNotNull(manager.getNotificationChannel(id)) { "no channel $id" }
}
