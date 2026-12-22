package com.nyx.nyxchat.ui.security

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.BadParcelableException
import android.os.Bundle
import androidx.navigation.NavController
import com.nyx.nyxchat.TestNyxChatApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The rule behind `MainActivity`'s intent: it acts on a plain launch of itself, whatever another
 * app put in the intent it was started with. Navigation's deep link extras, a URI, an action and
 * flags are all dropped; only the string extras the caller names are carried over. That the
 * NavHost then opens on the login screen is pinned by [ProcessDeathRestoreTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class LaunchIntentsTest {

    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).get()

    @Test
    fun `should hand back a plain launch of the activity when the intent carries a deep link`() {
        // Given - Navigation's deep link extras, a URI, an action, a category and task flags
        val sent = Intent(Intent.ACTION_VIEW, Uri.parse("https://nyxchat.co/chat/conversation-1"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra(NavController.KEY_DEEP_LINK_IDS, intArrayOf(0, HOME_ID))
            .putExtra(NavController.KEY_DEEP_LINK_ARGS, arrayListOf(Bundle(), Bundle()))
            .putExtra(NavController.KEY_DEEP_LINK_EXTRAS, Bundle().apply { putString("conversationId", "conversation-1") })
            .putExtra(NavController.KEY_DEEP_LINK_INTENT, Intent())
            .putExtra(NavController.KEY_DEEP_LINK_HANDLED, false)
            .putExtra(KEPT, "a value")

        // When
        val launch = LaunchIntents.sanitized(activity, sent)

        // Then - the activity's own class and nothing else
        assertPlainLaunch(launch)
    }

    @Test
    fun `should carry over only the string extras it is asked to keep`() {
        // Given
        val sent = Intent()
            .putExtra(NavController.KEY_DEEP_LINK_IDS, intArrayOf(0, HOME_ID))
            .putExtra(KEPT, "a value")
            .putExtra(OTHER, "another value")

        // When
        val launch = LaunchIntents.sanitized(activity, sent, keptStringExtras = listOf(KEPT, ABSENT))

        // Then
        assertEquals(activity.javaClass.name, launch.component?.className)
        assertEquals(setOf(KEPT), launch.extras?.keySet())
        assertEquals("a value", launch.getStringExtra(KEPT))
    }

    @Test
    fun `should leave out a kept extra that is not a string`() {
        // Given
        val sent = Intent().putExtra(KEPT, 42)

        // When
        val launch = LaunchIntents.sanitized(activity, sent, keptStringExtras = listOf(KEPT))

        // Then
        assertPlainLaunch(launch)
    }

    @Test
    fun `should keep no extra when the extras cannot be read`() {
        // Given - another app's parcel that does not unmarshal
        val sent = object : Intent() {
            override fun getStringExtra(name: String?): String = throw BadParcelableException("ClassNotFoundException when unmarshalling")
        }

        // When
        val launch = LaunchIntents.sanitized(activity, sent, keptStringExtras = listOf(KEPT))

        // Then
        assertPlainLaunch(launch)
    }

    @Test
    fun `should hand back a plain launch of the activity when there is no intent`() {
        assertPlainLaunch(LaunchIntents.sanitized(activity, null, keptStringExtras = listOf(KEPT)))
    }

    private fun assertPlainLaunch(launch: Intent) {
        assertEquals(activity.packageName, launch.component?.packageName)
        assertEquals(activity.javaClass.name, launch.component?.className)
        assertNull(launch.action)
        assertNull(launch.data)
        assertNull(launch.categories)
        assertEquals(0, launch.flags)
        assertNull(launch.extras)
    }

    private companion object {
        const val KEPT = "com.nyx.nyxchat.test.KEPT"
        const val OTHER = "com.nyx.nyxchat.test.OTHER"
        const val ABSENT = "com.nyx.nyxchat.test.ABSENT"

        /** HOME's id as Navigation names it after the route. */
        val HOME_ID = "android-app://androidx.navigation/home".hashCode()
    }
}
