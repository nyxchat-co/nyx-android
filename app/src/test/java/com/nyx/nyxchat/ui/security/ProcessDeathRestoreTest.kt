package com.nyx.nyxchat.ui.security

import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.core.os.bundleOf
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.components.BottomNavItem
import com.nyx.nyxchat.ui.navigation.LocalAppLocked
import com.nyx.nyxchat.ui.navigation.NavigationEvent
import com.nyx.nyxchat.ui.navigation.NavigationHandlerImpl
import com.nyx.nyxchat.ui.navigation.handleNavigationEvent
import com.nyx.nyxchat.ui.navigation.pastPin
import com.nyx.nyxchat.ui.notification.NotificationIntents
import com.nyx.nyxchat.ui.notification.NotificationRoute
import com.nyx.nyxchat.ui.notification.NotificationRouteHandler
import com.nyx.nyxchat.ui.notification.NotificationTaps
import com.nyx.nyxchat.ui.notification.PendingChatRequestStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * A process death never reopens a screen behind the PIN, and a recreation inside the process
 * keeps the screen without asking for it. Nor does a deep link in the intent the activity is
 * started with.
 *
 * Android keeps an activity's saved instance state when it kills a backgrounded app and creates the
 * activity again from it, in a new process, when the user comes back from the recents screen. That
 * state carries the navigation back stack. Restored as it is, it opens the new process straight on
 * the conversation the old one showed, and that screen's ViewModel loads the messages, with no PIN
 * asked; [ProcessInstanceState] keeps it out. The activity is exported, and Navigation follows a
 * deep link it finds in the activity's intent when the back stack is empty, as it now is in every
 * new process; [LaunchIntents] keeps that out.
 *
 * `MainActivity` needs the whole Hilt graph (Navia, SQLCipher, the Keystore), which Robolectric
 * cannot build, so [RestoreProbeActivity] stands in for it. It cleans its intent and restores the
 * way `MainActivity` does (`MainActivityRestoreWiringTest` pins that `MainActivity` still does):
 * `setIntent(LaunchIntents.sanitized(...))` and `super.onCreate(restorable(savedInstanceState))`,
 * with a stamp in `onSaveInstanceState`. It hosts what `MainNavigation` hosts: a `rememberNavController` NavHost over the app's own
 * login, home and chat routes, drawn once the start destination is known (LOGIN, for a set-up
 * install). Its chat screen's ViewModel starts loading the conversation named in its
 * SavedStateHandle from `init`, as ChatViewModel does. The steps between screens go through
 * [handleNavigationEvent], the events LogInScreen and the chat list send.
 *
 * A process death is simulated the way Android does it: the old activity stops, saves its state
 * and is destroyed with its ViewModels, the state goes through a parcel, and everything the process
 * held in memory ([SimulatedProcess], its [ProcessInstanceState] included) is replaced before a new
 * activity is created from that state.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ProcessDeathRestoreTest {

    private val controllers = mutableListOf<ActivityController<RestoreProbeActivity>>()

    @Before
    fun setUp() {
        RestoreProbeActivity.process = SimulatedProcess()
        RestoreProbeActivity.cleansIntent = true
    }

    @After
    fun tearDown() {
        controllers.filterNot { it.get().isDestroyed }.forEach { it.pause().stop().destroy() }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `should open on the PIN and load no conversation when a new process recreates the activity`() {
        // Given - unlocked and reading a conversation
        val controller = launch()
        unlockAndOpenConversation(controller)

        // When - the system kills the backgrounded app and the user returns from the recents screen
        val restored = launch(savedState = killProcess(controller))

        // Then - the new process shows the login screen and nothing behind it
        assertEquals(Destinations.LOGIN, restored.currentRoute())
        assertEquals(listOf(Destinations.LOGIN), RestoreProbeActivity.process.shownRoutes)
        assertEquals(emptyList<String>(), RestoreProbeActivity.process.loadedConversations)
    }

    @Test
    fun `should keep the conversation and ask for no PIN when the activity is recreated in the same process`() {
        // Given - unlocked and reading a conversation
        val controller = launch()
        unlockAndOpenConversation(controller)
        RestoreProbeActivity.process.shownRoutes.clear()

        // When - a rotation
        controller.recreate()
        controller.get().settle()

        // Then - the same conversation, its ViewModel kept rather than loading again, and no login
        assertEquals(Destinations.CHAT_ROUTE_WITH_MESSAGE, controller.currentRoute())
        assertEquals(listOf(Destinations.CHAT_ROUTE_WITH_MESSAGE), RestoreProbeActivity.process.shownRoutes)
        assertEquals(listOf(CONVERSATION_ID), RestoreProbeActivity.process.loadedConversations)
    }

    @Test
    fun `should draw nothing of the conversation when the activity is recreated in the same process after the lock`() {
        // Given - reading a conversation when the app locks, its database key gone with it
        val controller = launch()
        unlockAndOpenConversation(controller)
        RestoreProbeActivity.process.shownRoutes.clear()
        RestoreProbeActivity.process.isLocked = true

        // When - the system recreates the activity, which restores its back stack
        controller.recreate()
        controller.get().settle()

        // Then - not one frame of it, so none of its effects reads the closed database
        assertEquals(emptyList<String>(), RestoreProbeActivity.process.shownRoutes)
    }

    @Test
    fun `should keep a notification's tab for the PIN when the app locks while stopped and starts again`() {
        // Given - on the main screen, which the lock finds in the background
        val controller = launch()
        val activity = controller.get()
        activity.navController.handleNavigationEvent(NavigationEvent.NavigateAndClearStack(Destinations.HOME))
        activity.settle()
        controller.pause().stop()
        val process = RestoreProbeActivity.process
        process.isLocked = true

        // When - a tap starts the activity again, and the old screen starts with it before the next frame
        process.tapWhistles()
        controller.start().resume()
        shadowOf(Looper.getMainLooper()).idle()
        activity.navController.handleNavigationEvent(NavigationEvent.NavigateAndClearStack(Destinations.LOGIN))
        activity.settle()

        // Then - the old screen did not take it, and the main screen past the PIN does
        assertEquals(emptyList<BottomNavItem>(), process.openedTabs)
        process.isLocked = false
        activity.navController.handleNavigationEvent(NavigationEvent.NavigateAndClearStack(Destinations.HOME))
        activity.settle()
        assertEquals(listOf(BottomNavItem.WHISTLES), process.openedTabs)
    }

    @Test
    fun `should keep the conversation across a rotation in a process that started from an earlier one's state`() {
        // Given - a new process opened on the login screen after a process death, and the PIN passed there
        val first = launch()
        unlockAndOpenConversation(first)
        val restored = launch(savedState = killProcess(first))
        unlockAndOpenConversation(restored)
        RestoreProbeActivity.process.shownRoutes.clear()

        // When - a rotation
        restored.recreate()
        restored.get().settle()

        // Then - what the new process saved is its own, so it comes back
        assertEquals(Destinations.CHAT_ROUTE_WITH_MESSAGE, restored.currentRoute())
        assertEquals(listOf(Destinations.CHAT_ROUTE_WITH_MESSAGE), RestoreProbeActivity.process.shownRoutes)
        assertEquals(listOf(CONVERSATION_ID), RestoreProbeActivity.process.loadedConversations)
    }

    @Test
    fun `should open on the PIN and load no conversation when the starting intent deep links to a conversation`() {
        // Given - another app starts the activity with Navigation's deep link extras: the chat
        // destination by its id, the conversation as a deep link extra
        val intent = deepLinkToConversation()

        // When
        val launched = launch(intent = intent)

        // Then - the login screen, as for a plain launch, and nothing behind it
        assertEquals(Destinations.LOGIN, launched.currentRoute())
        assertEquals(listOf(Destinations.LOGIN), RestoreProbeActivity.process.shownRoutes)
        assertEquals(emptyList<String>(), RestoreProbeActivity.process.loadedConversations)
    }

    @Test
    fun `should follow the deep link past the PIN when the starting intent is not cleaned`() {
        // Given - the deep link of the test above, to an activity that acts on its intent as sent.
        // This is the bypass LaunchIntents closes, and what keeps that test from passing on a deep
        // link Navigation would not follow anyway.
        RestoreProbeActivity.cleansIntent = false
        val intent = deepLinkToConversation()

        // When
        val launched = launch(intent = intent)

        // Then - the conversation, its messages loading, with no PIN asked
        assertEquals(Destinations.CHAT_ROUTE_WITH_MESSAGE, launched.currentRoute())
        assertEquals(listOf(CONVERSATION_ID), RestoreProbeActivity.process.loadedConversations)
    }

    private fun launch(savedState: Bundle? = null, intent: Intent? = null): ActivityController<RestoreProbeActivity> {
        val controller = Robolectric.buildActivity(RestoreProbeActivity::class.java, intent)
        controllers += controller
        if (savedState == null) controller.setup() else controller.setup(savedState)
        controller.get().settle()
        return controller
    }

    /** The PIN, then a conversation from the chat list, as LogInScreen and ChatsScreen navigate. */
    private fun unlockAndOpenConversation(controller: ActivityController<RestoreProbeActivity>) {
        val activity = controller.get()
        assertEquals("the app opens on the PIN", Destinations.LOGIN, controller.currentRoute())

        activity.navController.handleNavigationEvent(NavigationEvent.NavigateAndClearStack(Destinations.HOME))
        activity.settle()
        activity.navController.handleNavigationEvent(NavigationEvent.Navigate(Destinations.chatRoute(CONVERSATION_ID)))
        activity.settle()

        assertEquals(Destinations.CHAT_ROUTE_WITH_MESSAGE, controller.currentRoute())
        assertEquals(CONVERSATION_ID, RestoreProbeActivity.process.loadedConversations.lastOrNull())
    }

    /**
     * Backgrounds the activity, lets the system save its state and kill the process, and returns
     * that state as a new process receives it. The next activity runs in a new [SimulatedProcess].
     */
    private fun killProcess(controller: ActivityController<RestoreProbeActivity>): Bundle {
        val outState = Bundle()
        controller.pause().stop().saveInstanceState(outState).destroy()
        shadowOf(Looper.getMainLooper()).idle()
        RestoreProbeActivity.process = SimulatedProcess()
        return outState.parceled().apply { classLoader = RestoreProbeActivity::class.java.classLoader }
    }

    /**
     * An intent with Navigation's deep link extras for [CONVERSATION_ID]'s chat screen. The ids are
     * read off the probe's graph, which names them after its routes, as a sender can work them out.
     */
    private fun deepLinkToConversation(): Intent {
        val probe = launch()
        val graph = probe.get().navController.graph
        val chat = checkNotNull(graph.findNode(Destinations.CHAT_ROUTE_WITH_MESSAGE)) { "the chat route is in the graph" }
        val ids = intArrayOf(graph.id, chat.id)
        probe.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
        RestoreProbeActivity.process = SimulatedProcess()

        return Intent()
            .putExtra(NavController.KEY_DEEP_LINK_IDS, ids)
            .putExtra(NavController.KEY_DEEP_LINK_EXTRAS, bundleOf("conversationId" to CONVERSATION_ID))
    }

    private fun ActivityController<RestoreProbeActivity>.currentRoute(): String? = get().navController.currentDestination?.route

    private fun Bundle.parceled(): Bundle {
        val parcel = Parcel.obtain()
        return try {
            writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            Bundle.CREATOR.createFromParcel(parcel)
        } finally {
            parcel.recycle()
        }
    }

    private companion object {
        const val CONVERSATION_ID = "conversation-1"
    }
}

/** What one process of the app holds in memory. A process death replaces it whole. */
internal class SimulatedProcess {
    val instanceState = ProcessInstanceState(UUID.randomUUID().toString())

    /** The routes whose screens were drawn, in order. */
    val shownRoutes = mutableListOf<String>()

    /** The conversations a chat screen's ViewModel started loading, in order. */
    val loadedConversations = mutableListOf<String>()

    var isLocked by mutableStateOf(false)

    private val intents = NotificationIntents(RuntimeEnvironment.getApplication())
    val taps = NotificationRouteHandler(intents, NavigationHandlerImpl(), PendingChatRequestStore())

    /** The tabs the main screen was asked for by [taps], in order. */
    val openedTabs = mutableListOf<BottomNavItem>()

    fun tapWhistles() {
        taps.handle(Intent(shadowOf(intents.forRoute(NotificationRoute.WHISTLES)).savedIntent))
    }
}

/**
 * `MainActivity`'s intent cleaning and restore, and `MainNavigation`'s NavHost, with stand-in
 * screens. See [ProcessDeathRestoreTest].
 *
 * Its Compose content runs on a [Recomposer] of its own, driven by [settle], for the reason
 * `NoPersonalizedLearningTest`'s `OwnedComposition` gives: the default window recomposer can be
 * left starved by another Robolectric test in the same JVM.
 */
internal class RestoreProbeActivity : AppCompatActivity() {
    private val clock = BroadcastFrameClock()
    private val scope = CoroutineScope(Dispatchers.Main + clock + Job())
    private val recomposer = Recomposer(scope.coroutineContext)
    private var frameTimeNanos = 0L
    private lateinit var composeView: ComposeView

    lateinit var navController: NavHostController
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_NyxKotlin)
        if (cleansIntent) intent = LaunchIntents.sanitized(this, intent)
        super.onCreate(process.instanceState.restorable(savedInstanceState))

        scope.launch { recomposer.runRecomposeAndApplyChanges() }
        composeView = ComposeView(this).apply {
            setParentCompositionContext(recomposer)
            setContent { CompositionLocalProvider(LocalAppLocked provides process.isLocked) { ProbeNavigation() } }
        }
        setContentView(composeView)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        process.instanceState.stamp(outState)
    }

    override fun onDestroy() {
        composeView.disposeComposition()
        recomposer.cancel()
        scope.cancel()
        super.onDestroy()
    }

    /** Delivers pending state changes and runs enough frames for a navigation to finish its transition. */
    fun settle() {
        repeat(SETTLE_FRAMES) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idle()
            frameTimeNanos += FRAME_NANOS
            clock.sendFrame(frameTimeNanos)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Composable
    private fun ProbeNavigation() {
        val navController = rememberNavController()
        this.navController = navController

        // Known only after the first composition, as NavigationViewModel's answer is.
        val startDestination by produceState<String?>(initialValue = null) { value = Destinations.LOGIN }

        startDestination?.let { destination ->
            NavHost(navController = navController, startDestination = destination) {
                composable(Destinations.LOGIN) { Shown(Destinations.LOGIN) }
                pastPin(Destinations.HOME) {
                    Shown(Destinations.HOME)
                    NotificationTaps(
                        handler = process.taps,
                        awaitUnlocked = { snapshotFlow { process.isLocked }.first { !it } },
                        openTab = { process.openedTabs += it },
                        openChat = {},
                        openUnread = {},
                    )
                }
                pastPin(
                    route = Destinations.CHAT_ROUTE_WITH_MESSAGE,
                    arguments = listOf(
                        navArgument("conversationId") { type = NavType.StringType },
                        navArgument("messageId") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        },
                    ),
                ) {
                    viewModel { ConversationProbeViewModel(createSavedStateHandle()) }
                    Shown(Destinations.CHAT_ROUTE_WITH_MESSAGE)
                }
            }
        }
    }

    @Composable
    private fun Shown(route: String) {
        DisposableEffect(route) {
            process.shownRoutes += route
            onDispose { }
        }
    }

    companion object {
        /** The process this activity runs in. A test replaces it to simulate a process death. */
        var process = SimulatedProcess()

        /** Whether [onCreate] cleans its intent as `MainActivity` does. Off only to show what that prevents. */
        var cleansIntent = true

        private const val SETTLE_FRAMES = 60
        private const val FRAME_NANOS = 16_000_000L
    }
}

/** Starts loading the conversation its route names, from `init`, as ChatViewModel does. */
internal class ConversationProbeViewModel(savedStateHandle: SavedStateHandle) : ViewModel() {
    init {
        RestoreProbeActivity.process.loadedConversations += savedStateHandle.get<String>("conversationId").orEmpty()
    }
}
