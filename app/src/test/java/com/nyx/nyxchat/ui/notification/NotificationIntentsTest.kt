package com.nyx.nyxchat.ui.notification

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.MainActivity
import com.nyx.nyxchat.ui.security.LaunchIntents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Pins R9 of `docs/protocols/push.md`, "What a woken app does" for notification taps: the `PendingIntent` is explicit
 * and immutable and starts `MainActivity` directly, and its routing extras count only with the
 * random token this process minted. `MainActivity` is exported, so any other intent, forged extras
 * and an old notification from before a process death included, is a plain launch. Each route
 * keeps a `PendingIntent` of its own, so a whistle notification and a chat one never share a tap.
 * The routing extras are the ones `MainActivity` keeps when it cleans the intent it is started with.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class NotificationIntentsTest {

    private val context: Application = RuntimeEnvironment.getApplication()
    private val intents = NotificationIntents(context)

    @Test
    fun `should route a tap on its own notification to the chat list`() {
        // Given
        val tap = savedIntent(intents.forRoute(NotificationRoute.CHAT_LIST))

        // Then
        assertEquals(NotificationRoute.CHAT_LIST, intents.routeOf(tap))
    }

    @Test
    fun `should route a tap on its own whistle notification to the Whistles tab`() {
        // Given
        val tap = savedIntent(intents.forRoute(NotificationRoute.WHISTLES))

        // Then
        assertEquals(NotificationRoute.WHISTLES, intents.routeOf(tap))
    }

    @Test
    fun `should still route a tap once MainActivity has cleaned its intent`() {
        // Given - a tap on a whistle notification, and an activity to clean it in
        val tap = savedIntent(intents.forRoute(NotificationRoute.WHISTLES))
        val activity = Robolectric.buildActivity(Activity::class.java).get()

        // When - cleaned as MainActivity cleans it, and cleaned of every extra
        val kept = LaunchIntents.sanitized(activity, tap, listOf(NotificationIntents.EXTRA_ROUTE, NotificationIntents.EXTRA_TOKEN))
        val plain = LaunchIntents.sanitized(activity, tap)

        // Then - the two routing extras are all a tap needs; a plain launch of the activity has no route
        assertEquals(NotificationRoute.WHISTLES, intents.routeOf(kept))
        assertNull(intents.routeOf(plain))
    }

    @Test
    fun `should give each route a PendingIntent of its own`() {
        // Given - the chat list's tap, and then the Whistles tab's, built while the first still shows
        val chatList = intents.forRoute(NotificationRoute.CHAT_LIST)
        val whistles = intents.forRoute(NotificationRoute.WHISTLES)

        // Then - distinct request codes, so building the second did not rewrite the first one's route
        assertNotEquals(shadowOf(chatList).requestCode, shadowOf(whistles).requestCode)
        assertEquals(NotificationRoute.CHAT_LIST, intents.routeOf(savedIntent(chatList)))
        assertEquals(NotificationRoute.WHISTLES, intents.routeOf(savedIntent(whistles)))
    }

    @Test
    fun `should start MainActivity directly with an explicit immutable intent`() {
        // When
        val pendingIntent = intents.forRoute(NotificationRoute.CHAT_LIST)

        // Then
        val shadow = shadowOf(pendingIntent)
        assertTrue("not an activity intent, so a trampoline would sit in between", shadow.isActivityIntent)
        assertEquals(ComponentName(context, MainActivity::class.java), shadow.savedIntent.component)
        assertTrue("the PendingIntent is mutable", shadow.flags and PendingIntent.FLAG_IMMUTABLE != 0)
    }

    @Test
    fun `should hand the tap to the running MainActivity`() {
        // When
        val tap = savedIntent(intents.forRoute(NotificationRoute.CHAT_LIST))

        // Then - an existing MainActivity receives it in onNewIntent instead of a second instance
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        assertEquals(flags, tap.flags and flags)
    }

    @Test
    fun `should treat forged routing extras as a plain launch`() {
        // Given - another app sends the exported MainActivity the routing extras with a guessed token
        intents.forRoute(NotificationRoute.CHAT_LIST)
        val forged = Intent(context, MainActivity::class.java)
            .putExtra(NotificationIntents.EXTRA_ROUTE, "chat_list")
            .putExtra(NotificationIntents.EXTRA_TOKEN, "guessed-token")

        // Then
        assertNull(intents.routeOf(forged))
    }

    @Test
    fun `should treat routing extras without a token as a plain launch`() {
        // Given
        intents.forRoute(NotificationRoute.CHAT_LIST)
        val withoutToken = Intent(context, MainActivity::class.java).putExtra(NotificationIntents.EXTRA_ROUTE, "chat_list")

        // Then
        assertNull(intents.routeOf(withoutToken))
    }

    @Test
    fun `should treat a token of the wrong type as a plain launch`() {
        // Given
        intents.forRoute(NotificationRoute.CHAT_LIST)
        val wrongType = Intent(context, MainActivity::class.java)
            .putExtra(NotificationIntents.EXTRA_ROUTE, "chat_list")
            .putExtra(NotificationIntents.EXTRA_TOKEN, 42)

        // Then
        assertNull(intents.routeOf(wrongType))
    }

    @Test
    fun `should treat the right token with an unknown route as a plain launch`() {
        // Given
        val tap = savedIntent(intents.forRoute(NotificationRoute.CHAT_LIST)).putExtra(NotificationIntents.EXTRA_ROUTE, "settings")

        // Then
        assertNull(intents.routeOf(tap))
    }

    @Test
    fun `should open an old notification from before a process death as a plain launch`() {
        // Given - a notification posted by an earlier process, then a new process with a token of its own
        val oldTap = savedIntent(NotificationIntents(context).forRoute(NotificationRoute.CHAT_LIST))
        intents.forRoute(NotificationRoute.CHAT_LIST)

        // Then
        assertNull(intents.routeOf(oldTap))
    }

    @Test
    fun `should route nothing before this process created a notification intent`() {
        // Given - a tap carrying some other process's token
        val oldTap = savedIntent(NotificationIntents(context).forRoute(NotificationRoute.CHAT_LIST))

        // Then - this process minted no token, so nothing can match it
        assertNull(intents.routeOf(oldTap))
    }

    @Test
    fun `should treat a forged backup route on the exported launcher as a plain launch`() {
        // Given - another app asks MainActivity for Create backup, with and without a token
        intents.forRoute(NotificationRoute.CHAT_LIST)
        val bare = Intent(context, MainActivity::class.java).putExtra(NotificationIntents.EXTRA_ROUTE, "backup")
        val guessed = Intent(bare).putExtra(NotificationIntents.EXTRA_TOKEN, "guessed-token")

        // Then - the reminder has no route of MainActivity: it goes through its own trampoline
        assertNull(intents.routeOf(bare))
        assertNull(intents.routeOf(guessed))
    }

    @Test
    fun `should treat a plain launch as no route`() {
        assertNull(intents.routeOf(null))
        assertNull(intents.routeOf(Intent(Intent.ACTION_MAIN)))
    }

    @Test
    fun `should mint the token once per process`() {
        // Given
        val first = savedIntent(intents.forRoute(NotificationRoute.CHAT_LIST))

        // When
        val second = savedIntent(intents.forRoute(NotificationRoute.CHAT_LIST))

        // Then
        assertEquals(
            first.getStringExtra(NotificationIntents.EXTRA_TOKEN),
            second.getStringExtra(NotificationIntents.EXTRA_TOKEN),
        )
    }

    /** A copy of what the [pendingIntent] starts, taken before a later PendingIntent can update it. */
    private fun savedIntent(pendingIntent: PendingIntent): Intent = Intent(shadowOf(pendingIntent).savedIntent)
}
