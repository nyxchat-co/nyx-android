package com.nyx.nyxchat.ui.notification

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.nyx.nyxchat.ui.components.BottomNavItem
import com.nyx.nyxchat.utils.rememberPlatformContext
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.launch

/** The handler that turns a notification tap into a main-screen tab, from the application's component. */
@Composable
fun rememberNotificationRouteHandler(): NotificationRouteHandler {
    val context = rememberPlatformContext()
    return remember(context) {
        EntryPointAccessors.fromApplication(context.applicationContext, NotificationRouteHandlerProvider::class.java).notificationRouteHandler()
    }
}

/**
 * Opens what the notification taps asked [handler] for, while the screen is started and the app
 * unlocked. After the lock a screen starts once more before the login screen replaces it, and a tap
 * it took then would be gone with it.
 */
@Composable
internal fun NotificationTaps(
    handler: NotificationRouteHandler,
    awaitUnlocked: suspend () -> Unit,
    openTab: (BottomNavItem) -> Unit,
    openChat: suspend (String) -> Unit,
    openUnread: suspend () -> Unit,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(handler, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            awaitUnlocked()
            launch { handler.tabRequests.collect { openTab(it) } }
            handler.chatRequests.serve(openChat, openUnread)
        }
    }
}
