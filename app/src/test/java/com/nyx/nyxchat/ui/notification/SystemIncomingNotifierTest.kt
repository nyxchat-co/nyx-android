package com.nyx.nyxchat.ui.notification

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.NotificationManagerCompat
import androidx.core.os.LocaleListCompat
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.ui.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Pins what a stored message, whistle message or connection shows outside the app
 * (`docs/protocols/push.md`, "What a woken app does"): one fixed text per kind and nothing else, never while the
 * app is in the foreground, one notification per kind, a tap that opens the list that shows the
 * kind through the routing token of R9, and the text in the language the user picked in Nyx. Also
 * pins how they are taken back: clearing removes the notifications of the kinds it names and
 * nothing else, and both a clear and a return to the foreground make the next arrival alert again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class SystemIncomingNotifierTest {

    private val context: Application = RuntimeEnvironment.getApplication()
    private val manager: NotificationManager = context.getSystemService(NotificationManager::class.java)
    private val intents = NotificationIntents(context)
    private val strings = AppLanguageStrings(context)

    private var inForeground = false
    private var onlyCallShows = false
    private var now = 10_000_000L

    private val notifier = newProcess()

    private fun newProcess() = SystemIncomingNotifier(
        context = context,
        intents = intents,
        strings = strings,
        isInForeground = { inForeground },
        onlyCallShows = { onlyCallShows },
        elapsedRealtime = { now },
        wallClock = { WALL + now },
    )

    @Before
    fun setUp() {
        NotificationChannelRegistry(context, strings).register()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun tearDown() {
        // The language picked in the app is static in AppCompat below API 33.
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())
    }

    @Test
    fun `should post the neutral New message for a chat`() {
        // When
        notifier.notifyIncoming(NotificationKind.CHAT)

        // Then
        assertEquals("New message", posted().title())
    }

    @Test
    fun `should say the same text for a chat, a whistle and an unreadable wake, so a whistle cannot be told from a chat`() {
        // When
        notifier.notifyIncoming(NotificationKind.CHAT)
        notifier.notifyIncoming(NotificationKind.WHISTLE)
        notifier.notifyWake(setOf(NotificationKind.MESSAGE))

        // Then - one notification, one text
        val notifications = manager.activeNotifications
        assertEquals(1, notifications.size)
        assertEquals(setOf("New message"), notifications.map { it.notification.title() }.toSet())
    }

    @Test
    fun `should post the neutral New message for a whistle, naming no organisation`() {
        // When
        notifier.notifyIncoming(NotificationKind.WHISTLE)

        // Then
        assertEquals("New message", posted().title())
    }

    @Test
    fun `should open the chat when every message came from it, by its internal id`() {
        // When
        notifier.notifyChatIncoming("chat-1")
        notifier.notifyChatWake("chat-1")

        // Then
        val tap = Intent(shadowOf(posted().contentIntent).savedIntent)
        assertEquals(NotificationRoute.CHAT, intents.routeOf(tap))
        assertEquals("chat-1", intents.chatOf(tap))
    }

    @Test
    fun `should open the list once a second chat or a message that names none is waiting`() {
        // When - two chats
        notifier.notifyChatIncoming("chat-1")
        notifier.notifyChatIncoming("chat-2")

        // Then
        assertEquals(NotificationRoute.NEW_MESSAGE, intents.routeOf(Intent(shadowOf(posted().contentIntent).savedIntent)))

        // When - the notification is taken back, and a wake names no chat after one that did
        notifier.clearIncoming(setOf(NotificationKind.CHAT))
        notifier.notifyChatIncoming("chat-1")
        notifier.notifyWake(setOf(NotificationKind.CHAT))

        // Then
        assertEquals(NotificationRoute.NEW_MESSAGE, intents.routeOf(Intent(shadowOf(posted().contentIntent).savedIntent)))
    }

    @Test
    fun `should start again from the next chat once the notification was cleared`() {
        notifier.notifyChatIncoming("chat-1")
        notifier.notifyChatIncoming("chat-2")
        notifier.clearIncoming(setOf(NotificationKind.CHAT))

        notifier.notifyChatIncoming("chat-2")

        assertEquals("chat-2", intents.chatOf(Intent(shadowOf(posted().contentIntent).savedIntent)))
    }

    @Test
    fun `should post New connection for a connection`() {
        // When
        notifier.notifyIncoming(NotificationKind.CONNECTION)

        // Then
        assertEquals("New connection", posted().title())
    }

    @Test
    fun `should post every kind on the messages channel`() {
        // When
        STORED_KINDS.forEach(notifier::notifyIncoming)

        // Then
        assertEquals(listOf("messages", "messages"), shadowOf(manager).allNotifications.map { it.channelId })
    }

    @Test
    fun `should post nothing while the app is in the foreground`() {
        // Given
        inForeground = true

        // When
        STORED_KINDS.forEach(notifier::notifyIncoming)

        // Then
        assertEquals(0, shadowOf(manager).size())
    }

    @Test
    fun `should post one silent notification while only a call window is in front, and alert for the next message after the call`() {
        // Given
        inForeground = true
        onlyCallShows = true

        // When
        repeat(2) { notifier.notifyChatIncoming("chat-1") }

        // Then
        assertEquals(Notification.GROUP_ALERT_SUMMARY, posted().groupAlertBehavior)

        // When - the call is over
        inForeground = false
        onlyCallShows = false
        notifier.notifyChatIncoming("chat-1")

        // Then
        assertEquals(Notification.GROUP_ALERT_ALL, posted().groupAlertBehavior)
        assertFalse(posted().onlyAlertsOnce())
    }

    @Test
    fun `should give a chat, a whistle and an unreadable wake one id and one group, and the connection its own`() {
        // When
        STORED_KINDS.forEach(notifier::notifyIncoming)
        notifier.notifyWake(setOf(NotificationKind.MESSAGE))

        // Then
        val notifications = manager.activeNotifications
        assertEquals(2, notifications.size)
        assertEquals(2, notifications.map { it.id }.toSet().size)
        assertEquals(2, notifications.map { it.notification.group }.toSet().size)
    }

    @Test
    fun `should keep the shared notification while another of its kinds is unseen, and take it with the last`() {
        notifier.notifyIncoming(NotificationKind.CHAT)
        notifier.notifyIncoming(NotificationKind.WHISTLE)

        notifier.clearIncoming(setOf(NotificationKind.CHAT))
        assertEquals(1, manager.activeNotifications.size)

        notifier.clearIncoming(setOf(NotificationKind.WHISTLE))
        assertEquals(0, manager.activeNotifications.size)
    }

    @Test
    fun `should keep one notification per kind however many arrive`() {
        // When
        repeat(3) { notifier.notifyIncoming(NotificationKind.CHAT) }

        // Then
        assertEquals(1, shadowOf(manager).size())
    }

    @Test
    fun `should carry the fixed text and nothing that names a sender, a conversation or a count`() {
        // When
        notifier.notifyIncoming(NotificationKind.CHAT)

        // Then
        val notification = posted()
        val extras = notification.extras
        assertEquals("New message", notification.title())
        assertNull(extras.getCharSequence(Notification.EXTRA_TEXT))
        assertNull(extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        assertNull(extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
        assertNull(extras.getCharSequence(Notification.EXTRA_INFO_TEXT))
        assertNull(extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES))
        assertNull(extras.getParcelableArrayList<android.app.Person>(Notification.EXTRA_PEOPLE_LIST))
        assertNull(notification.tickerText)
        assertEquals(0, notification.number)
        assertEquals(0, notification.actions?.size ?: 0)
        assertNull(notification.publicVersion)
        assertEquals(Notification.VISIBILITY_PUBLIC, notification.visibility)
    }

    @Test
    fun `should open the chat list through MainActivity with the routing token`() {
        // When
        notifier.notifyIncoming(NotificationKind.CHAT)

        // Then
        val notification = posted()
        val contentIntent: PendingIntent = notification.contentIntent
        val shadow = shadowOf(contentIntent)
        assertTrue("the tap does not start an activity", shadow.isActivityIntent)
        assertEquals(ComponentName(context, MainActivity::class.java), shadow.savedIntent.component)
        assertEquals(NotificationRoute.NEW_MESSAGE, intents.routeOf(Intent(shadow.savedIntent)))
        assertTrue("the tap does not dismiss the notification", notification.flags and Notification.FLAG_AUTO_CANCEL != 0)
    }

    @Test
    fun `should open the list that shows each kind`() {
        // A whistle opens the Whistles tab, which is the only list of whistles; the others the chat list
        val routes = listOf(NotificationKind.CHAT, NotificationKind.WHISTLE, NotificationKind.CONNECTION).associateWith { kind ->
            notifier.notifyIncoming(kind)
            intents.routeOf(Intent(shadowOf(posted().contentIntent).savedIntent)).also { notifier.clearIncoming() }
        }

        assertEquals(
            mapOf(
                NotificationKind.CHAT to NotificationRoute.NEW_MESSAGE,
                NotificationKind.WHISTLE to NotificationRoute.WHISTLES,
                NotificationKind.CONNECTION to NotificationRoute.CHAT_LIST,
            ),
            routes,
        )
    }

    @Test
    fun `should alert once and update silently for thirty minutes`() {
        // Given
        notifier.notifyIncoming(NotificationKind.CHAT)
        assertFalse("the first notification of a kind does not alert", posted().onlyAlertsOnce())

        // When - another chat message 29 minutes later, the notification still showing
        now += 29 * MINUTE
        notifier.notifyIncoming(NotificationKind.CHAT)

        // Then
        assertTrue("re-alerted within 30 minutes", posted().onlyAlertsOnce())

        // When - and another 31 minutes after the first alert
        now += 2 * MINUTE
        notifier.notifyIncoming(NotificationKind.CHAT)

        // Then
        assertFalse("no re-alert after 30 minutes", posted().onlyAlertsOnce())
    }

    @Test
    fun `should alert again once the earlier notification was dismissed`() {
        // Given
        notifier.notifyIncoming(NotificationKind.CHAT)
        manager.cancelAll()

        // When
        now += MINUTE
        notifier.notifyIncoming(NotificationKind.CHAT)

        // Then
        assertFalse(posted().onlyAlertsOnce())
    }

    @Test
    fun `should count the thirty minutes per kind`() {
        // Given
        notifier.notifyIncoming(NotificationKind.CHAT)

        // When
        now += MINUTE
        notifier.notifyIncoming(NotificationKind.CONNECTION)

        // Then
        val connection = manager.activeNotifications.single { it.notification.title() == "New connection" }.notification
        assertFalse(connection.onlyAlertsOnce())
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.VANILLA_ICE_CREAM])
    fun `should post nothing without the notification permission`() {
        // Given
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)

        // When
        notifier.notifyIncoming(NotificationKind.CHAT)

        // Then
        assertEquals(0, shadowOf(manager).size())
    }

    @Test
    fun `should post nothing while the user has notifications blocked`() {
        // Given
        shadowOf(manager).setNotificationsEnabled(false)

        // When
        notifier.notifyIncoming(NotificationKind.CHAT)

        // Then
        assertEquals(0, shadowOf(manager).size())
    }

    @Test
    fun `should take the three kind notifications out of the shade when cleared`() {
        // Given
        STORED_KINDS.forEach(notifier::notifyIncoming)

        // When - the chat list is on screen
        notifier.clearIncoming()

        // Then
        assertEquals(0, manager.activeNotifications.size)
    }

    @Test
    fun `should leave the whistle notification when the chat list clears its kinds`() {
        // Given
        STORED_KINDS.forEach(notifier::notifyIncoming)

        // When - the Chats tab is on screen
        notifier.clearIncoming(setOf(NotificationKind.CHAT, NotificationKind.CONNECTION))

        // Then - the whistle's notification has the id and group of the chat's
        assertEquals(listOf(group(NotificationKind.WHISTLE)), manager.activeNotifications.map { it.notification.group })
        assertEquals(1, manager.activeNotifications.size)
    }

    @Test
    fun `should leave the chat and connection notifications when the Whistles tab clears its kind`() {
        // Given
        STORED_KINDS.forEach(notifier::notifyIncoming)

        // When - the Whistles tab is on screen
        notifier.clearIncoming(setOf(NotificationKind.WHISTLE))

        // Then
        assertEquals(
            setOf(group(NotificationKind.CHAT), group(NotificationKind.CONNECTION)),
            manager.activeNotifications.map { it.notification.group }.toSet(),
        )
        assertEquals(2, manager.activeNotifications.size)
    }

    @Test
    fun `should keep the alert interval of a kind the clear left showing`() {
        // Given - a whistle message alerted, and the user then opened the chat list
        notifier.notifyIncoming(NotificationKind.WHISTLE)
        notifier.clearIncoming(setOf(NotificationKind.CHAT, NotificationKind.CONNECTION))

        // When - another whistle message five minutes later, its notification still showing
        now += 5 * MINUTE
        notifier.notifyIncoming(NotificationKind.WHISTLE)

        // Then - the user has not seen the whistles yet, so the update stays silent as before
        assertTrue("the chat list re-armed the whistle alert", posted().onlyAlertsOnce())
    }

    @Test
    fun `should leave the other notifications of the registry alone when cleared`() {
        // Given - a transfer notification beside a chat one
        notifier.notifyIncoming(NotificationKind.CHAT)
        val transfer = NotificationChannelSpec.TRANSFERS.builder(context).setSmallIcon(R.drawable.logo).build()
        NotificationManagerCompat.from(context).notify(OTHER_NOTIFICATION_ID, transfer)

        // When
        notifier.clearIncoming()

        // Then
        assertEquals(listOf(OTHER_NOTIFICATION_ID), manager.activeNotifications.map { it.id })
    }

    @Test
    fun `should alert within thirty minutes once the notifications were cleared`() {
        // Given - a chat message alerted, and the user then opened the chat list
        notifier.notifyIncoming(NotificationKind.CHAT)
        notifier.clearIncoming()

        // When - another chat message five minutes later
        now += 5 * MINUTE
        notifier.notifyIncoming(NotificationKind.CHAT)

        // Then
        assertFalse("a new message after the chat list was seen did not alert", posted().onlyAlertsOnce())
    }

    @Test
    fun `should alert within thirty minutes once the app was in the foreground, the notification still showing`() {
        // Given - a chat message alerted; the user came back to the app on a conversation, not the
        // chat list, and left again
        notifier.notifyIncoming(NotificationKind.CHAT)
        notifier.forgetAlerts()
        assertEquals("the return to the foreground took the notification away", 1, manager.activeNotifications.size)

        // When - another chat message five minutes later
        now += 5 * MINUTE
        notifier.notifyIncoming(NotificationKind.CHAT)

        // Then
        assertFalse("a new message after the user was in the app did not alert", posted().onlyAlertsOnce())
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.R])
    fun `should post the text in the language picked in Nyx below API 33`() {
        // Given - the system speaks English, and the user picked Srpski in Nyx
        notifier.notifyIncoming(NotificationKind.CHAT)
        assertEquals("New message", posted().title())
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("sr"))

        // When - the next arrival, with no restart in between
        notifier.notifyIncoming(NotificationKind.CHAT)

        // Then
        assertEquals("Nova poruka", posted().title())
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.VANILLA_ICE_CREAM], qualifiers = "sr")
    fun `should post the text in the language the platform gives the app from API 33`() {
        // When - the platform applies the per-app language to the Application itself
        notifier.notifyIncoming(NotificationKind.WHISTLE)

        // Then
        assertEquals("Nova poruka", posted().title())
    }

    // push wakes

    @Test
    fun `should post each kind a wake carries, alerting, while the app is in the background`() {
        // When
        notifier.notifyWake(setOf(NotificationKind.CHAT, NotificationKind.WHISTLE))

        // Then
        val notifications = manager.activeNotifications.map { it.notification }
        assertEquals(setOf("New message"), notifications.map { it.title() }.toSet())
        assertEquals("a chat and a whistle share one notification", 1, notifications.size)
        notifications.forEach { notification ->
            assertFalse(notification.onlyAlertsOnce())
            assertEquals(Notification.GROUP_ALERT_ALL, notification.groupAlertBehavior)
            assertEquals("messages", notification.channelId)
        }
    }

    @Test
    fun `should alert only with Do Not Disturb off, whatever exceptions the user allowed`() {
        val filters = mapOf(
            NotificationManager.INTERRUPTION_FILTER_ALL to Notification.GROUP_ALERT_ALL,
            NotificationManager.INTERRUPTION_FILTER_PRIORITY to Notification.GROUP_ALERT_SUMMARY,
            NotificationManager.INTERRUPTION_FILTER_ALARMS to Notification.GROUP_ALERT_SUMMARY,
            NotificationManager.INTERRUPTION_FILTER_NONE to Notification.GROUP_ALERT_SUMMARY,
        )
        for ((filter, expected) in filters) {
            // Given
            manager.setInterruptionFilter(filter)
            manager.cancelAll()

            // When
            notifier.notifyIncoming(NotificationKind.CHAT)

            // Then
            assertEquals("filter=$filter", expected, posted().groupAlertBehavior)
        }
    }

    @Test
    fun `should post a wake silently while the app is in the foreground`() {
        // Given
        inForeground = true

        // When
        notifier.notifyWake(setOf(NotificationKind.CONNECTION))

        // Then - posted, as the design's foreground row says, and silent
        val notification = posted()
        assertEquals("New connection", notification.title())
        assertEquals(Notification.GROUP_ALERT_SUMMARY, notification.groupAlertBehavior)
    }

    @Test
    fun `should post a quiet wake silently even when nothing of its kind shows yet`() {
        // When
        notifier.notifyQuietWake(setOf(NotificationKind.MESSAGE))

        // Then
        val notification = posted()
        assertEquals("New message", notification.title())
        assertEquals(Notification.GROUP_ALERT_SUMMARY, notification.groupAlertBehavior)
    }

    @Test
    fun `should post New message on the messages channel, opening the chat list`() {
        // When
        notifier.notifyWake(setOf(NotificationKind.MESSAGE))

        // Then
        val notification = posted()
        assertEquals("New message", notification.title())
        assertEquals("messages", notification.channelId)
        assertEquals(Notification.VISIBILITY_PUBLIC, notification.visibility)
        assertNull(notification.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertEquals(NotificationRoute.NEW_MESSAGE, intents.routeOf(Intent(shadowOf(notification.contentIntent).savedIntent)))
    }

    @Test
    fun `should give New message the id of a chat`() {
        // When
        STORED_KINDS.forEach(notifier::notifyIncoming)
        notifier.notifyWake(setOf(NotificationKind.MESSAGE))

        // Then
        assertEquals(2, manager.activeNotifications.map { it.id }.toSet().size)
    }

    @Test
    fun `should share one notification per kind between a wake and a stored arrival`() {
        // When
        notifier.notifyWake(setOf(NotificationKind.CHAT))
        notifier.notifyIncoming(NotificationKind.CHAT)
        notifier.notifyWake(setOf(NotificationKind.CHAT))

        // Then
        assertEquals(1, shadowOf(manager).size())
    }

    @Test
    fun `should re-alert a wake at most once in thirty minutes`() {
        // Given
        notifier.notifyWake(setOf(NotificationKind.WHISTLE))

        // When - a duplicate wake five minutes later
        now += 5 * MINUTE
        notifier.notifyWake(setOf(NotificationKind.WHISTLE))

        // Then - posted again, quietly
        assertTrue(posted().onlyAlertsOnce())
    }

    @Test
    fun `should take New message out with the chat list's kinds`() {
        // Given
        notifier.notifyWake(setOf(NotificationKind.MESSAGE, NotificationKind.WHISTLE))

        // When
        notifier.clearIncoming(setOf(NotificationKind.CHAT, NotificationKind.CONNECTION, NotificationKind.MESSAGE))

        // Then
        assertEquals(listOf(group(NotificationKind.WHISTLE)), manager.activeNotifications.map { it.notification.group })
    }

    @Test
    fun `should post no wake while the user has notifications blocked`() {
        // Given
        shadowOf(manager).setNotificationsEnabled(false)

        // When
        notifier.notifyWake(setOf(NotificationKind.CHAT))

        // Then
        assertEquals(0, shadowOf(manager).size())
    }

    @Test
    fun `should show message wakes while notifications are allowed and the messages channel is not blocked`() {
        assertTrue(notifier.canShowMessageWakes())
    }

    @Test
    fun `should not show message wakes while the user has notifications blocked`() {
        shadowOf(manager).setNotificationsEnabled(false)

        assertFalse(notifier.canShowMessageWakes())
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.VANILLA_ICE_CREAM])
    fun `should not show message wakes without the notification permission`() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)

        assertFalse(notifier.canShowMessageWakes())
    }

    @Test
    fun `should not show message wakes while the messages channel is blocked`() {
        // Given - the user set the channel to "off" in Android's settings
        manager.getNotificationChannel("messages").importance = NotificationManager.IMPORTANCE_NONE
        manager.createNotificationChannel(manager.getNotificationChannel("messages"))

        // Then
        assertEquals(NotificationManager.IMPORTANCE_NONE, manager.getNotificationChannel("messages").importance)
        assertFalse(notifier.canShowMessageWakes())
    }

    @Test
    fun `should withhold the New message of a wake beside the ring of a push, and leave any other`() {
        class Case(val name: String, val shows: List<String>, val steps: () -> Unit)
        val wake = setOf(NotificationKind.CHAT)
        listOf(
            Case("2 s before the ring", emptyList()) {
                notifier.notifyWake(wake)
                now += 2_000
                notifier.pushRingStarted()
            },
            Case("2 s before the ring, posted by a process that died", emptyList()) {
                newProcess().notifyWake(wake)
                now += 2_000
                notifier.pushRingStarted()
            },
            Case("20 s before the ring", listOf("New message")) {
                notifier.notifyWake(wake)
                now += 20_000
                notifier.pushRingStarted()
            },
            Case("beside an older one", listOf("New message")) {
                notifier.notifyWake(wake)
                now += 20_000
                notifier.notifyWake(wake)
                now += 2_000
                notifier.pushRingStarted()
            },
            Case("a message that is stored here", listOf("New message")) {
                notifier.notifyIncoming(NotificationKind.CHAT)
                now += 2_000
                notifier.pushRingStarted()
            },
            Case("while it rings", emptyList()) {
                notifier.pushRingStarted()
                notifier.notifyWake(wake)
                notifier.notifyQuietWake(wake)
            },
            Case("a connection while it rings", listOf("New connection")) {
                notifier.pushRingStarted()
                notifier.notifyWake(wake + NotificationKind.CONNECTION)
            },
        ).forEach { case ->
            case.steps()

            assertEquals(case.name, case.shows, manager.activeNotifications.map { it.notification.title() })
            manager.cancelAll()
            notifier.pushRingOver(opened = true)
        }
    }

    @Test
    fun `should post a withheld New message without a sound once the ring is over, unless the app was opened or a missed call says so`() {
        class Case(val name: String, val posts: Boolean, val opened: Boolean = false, val woken: Boolean = true, val missedAt: Long? = null)
        listOf(
            Case("nothing else is left", posts = true),
            Case("an earlier missed call", posts = true, missedAt = -60_000),
            Case("the missed call of the ring", posts = false, missedAt = 30_000),
            Case("the app was opened", posts = false, opened = true),
            Case("no wake came", posts = false, woken = false),
        ).forEach { case ->
            if (case.woken) notifier.notifyWake(setOf(NotificationKind.CHAT))
            now += 2_000
            notifier.pushRingStarted()
            case.missedAt?.let {
                manager.notify(OTHER_NOTIFICATION_ID, Notification.Builder(context, "calls_missed").setSmallIcon(R.drawable.logo).setCategory(Notification.CATEGORY_MISSED_CALL).setWhen(WALL + now + it).build())
            }
            now += 30_000

            notifier.pushRingOver(case.opened)

            val messages = manager.activeNotifications.map { it.notification }.filter { it.category == Notification.CATEGORY_MESSAGE }
            assertEquals(case.name, if (case.posts) listOf("New message") else emptyList<String>(), messages.map { it.title() })
            assertTrue(case.name, messages.all { it.groupAlertBehavior == Notification.GROUP_ALERT_SUMMARY })
            manager.cancelAll()
        }
    }

    private fun posted(): Notification = manager.activeNotifications.single().notification

    private fun group(kind: NotificationKind): String = when (kind) {
        NotificationKind.CHAT, NotificationKind.WHISTLE, NotificationKind.MESSAGE -> "com.nyx.nyxchat.notification.message"
        else -> "com.nyx.nyxchat.notification.${kind.name.lowercase()}"
    }

    private fun Notification.title(): String? = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()

    private fun Notification.onlyAlertsOnce(): Boolean = flags and Notification.FLAG_ONLY_ALERT_ONCE != 0

    private companion object {
        const val MINUTE = 60_000L
        const val WALL = 1_800_000_000_000L

        /** The kinds an open socket stores; the neutral [NotificationKind.MESSAGE] comes only from a wake. */
        val STORED_KINDS = listOf(NotificationKind.CHAT, NotificationKind.WHISTLE, NotificationKind.CONNECTION)

        /** A notification of another poster on the registry, such as a transfer. */
        const val OTHER_NOTIFICATION_ID = 42
    }
}
