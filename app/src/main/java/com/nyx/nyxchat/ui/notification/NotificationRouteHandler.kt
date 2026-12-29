package com.nyx.nyxchat.ui.notification

import android.content.Intent
import com.nyx.nyxchat.di.AppNavigation
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.components.BottomNavItem
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Acts on a notification tap that reaches `MainActivity` (`docs/protocols/push.md`, "What a woken app does").
 *
 * A tap that [NotificationIntents] accepts brings forward the list that shows what the notification
 * announced: the Chats tab for a chat message or a connection, the Whistles tab for a whistle
 * message, and for a tap that names one chat that chat too, opened by the main screen after the PIN. It pops the back stack to HOME and asks the main screen for that tab. It never navigates
 * to HOME, so it cannot open the signed-in screens past the PIN. The app lock empties the back
 * stack and leaves only the login screen on it, so while the app is locked HOME is not there to
 * pop to; and a pop never takes the login screen off the stack in any case
 * (`handleNavigationEvent`). The lock and the tap therefore leave the login screen on top in either
 * order. After the PIN the app opens on HOME, and the main screen still takes the tab it was asked
 * for.
 *
 * The tab requests share one conflated channel, so of taps made in quick succession, or while the
 * app is locked, the last one wins.
 */
@Singleton
class NotificationRouteHandler
@Inject
constructor(
    private val intents: NotificationIntents,
    @AppNavigation private val navigationHandler: NavigationHandler,
    val chatRequests: PendingChatRequestStore,
) {
    private val tabChannel = Channel<BottomNavItem>(Channel.CONFLATED)

    /** The tab the latest tap asked for; the main screen switches to it. */
    val tabRequests: Flow<BottomNavItem> = tabChannel.receiveAsFlow()

    /**
     * For a tap that reaches the running activity (`onNewIntent`).
     *
     * @return whether [intent] was a notification tap of this process; anything else is a plain launch.
     */
    fun handle(intent: Intent?): Boolean {
        val route = intents.routeOf(intent) ?: return false
        Logger.i(TAG, "Notification tap with route ${route.extra} reached the running app")
        navigationHandler.popUpTo(Destinations.HOME, inclusive = false)
        tabChannel.trySend(route.tab)
        offerChat(intent)
        return true
    }

    /**
     * For the intent that created the activity: a tap while the process lived on without one. There
     * is no back stack yet, so nothing is popped; the app opens on the PIN, or on Home while the
     * session is still usable, and the tab request waits for the main screen.
     *
     * @return whether [intent] was a notification tap of this process; anything else is a plain launch.
     */
    fun handleStartingIntent(intent: Intent?): Boolean {
        val route = intents.routeOf(intent) ?: return false
        Logger.i(TAG, "Notification tap with route ${route.extra} started the app")
        tabChannel.trySend(route.tab)
        offerChat(intent)
        return true
    }

    /** A chat tap parks the chat's id; the main screen opens it once the PIN is past. */
    private fun offerChat(intent: Intent?) {
        intents.chatOf(intent)?.let(chatRequests::offer)
        if (intents.routeOf(intent) == NotificationRoute.NEW_MESSAGE) chatRequests.offerUnread()
    }

    private val NotificationRoute.tab: BottomNavItem
        get() = when (this) {
            NotificationRoute.CHAT_LIST, NotificationRoute.CHAT, NotificationRoute.NEW_MESSAGE -> BottomNavItem.CHATS
            NotificationRoute.WHISTLES -> BottomNavItem.WHISTLES
            NotificationRoute.CALLS -> BottomNavItem.CALLS
        }

    private companion object {
        const val TAG = "NotificationRoute"
    }
}

/** Lets the main screen, which is not injected, collect [NotificationRouteHandler.tabRequests]. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface NotificationRouteHandlerProvider {
    fun notificationRouteHandler(): NotificationRouteHandler
}
