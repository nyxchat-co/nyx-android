package com.nyx.nyxchat.ui.navigation

import androidx.navigation.NavController
import androidx.navigation.NavOptionsBuilder
import com.nyx.nyxchat.ui.Destinations
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Navigation event that represents a navigation action
 */
sealed class NavigationEvent {
    data class Navigate(
        val route: String,
        val builder: NavOptionsBuilder.() -> Unit = {},
    ) : NavigationEvent()

    object NavigateUp : NavigationEvent()

    data class PopUpTo(
        val route: String,
        val inclusive: Boolean = false,
    ) : NavigationEvent()

    data class NavigateAndClearStack(
        val route: String,
    ) : NavigationEvent()

    /** Back to the open chat, everything above it gone; [leaving] is popped instead when no chat is below. */
    data class ReturnToChat(
        val route: String,
        val leaving: String,
    ) : NavigationEvent()
}

/**
 * Interface for navigation handler
 */
interface NavigationHandler {
    val navigationEvents: Flow<NavigationEvent>

    fun navigate(
        route: String,
        builder: NavOptionsBuilder.() -> Unit = {},
    )

    fun navigateUp()

    fun popUpTo(
        route: String,
        inclusive: Boolean = false,
    )

    fun navigateAndClearStack(route: String)

    /**
     * Shows the chat at [route] by returning to the one already open below, so it is not pushed a
     * second time; with none below, [leaving] is replaced by it.
     */
    fun returnToChat(route: String, leaving: String)
}

/**
 * The app's navigation hub: hands each event to the started collectors it is meant for, and holds it
 * while none of them collects.
 *
 * More than one `MainActivity` can be started at once (a share opened in a task of its own, split
 * screen, a floating window), each with its own controller. Who gets an event:
 * - a [NavigationEvent.NavigateAndClearStack] (the lock, the PIN, the end of setup or restore) goes
 *   to every started collector, so no window keeps a screen the lock has closed, or the login
 *   screen after a correct PIN;
 * - any other event sent through a [scoped] handler goes to the collectors of that handler only:
 *   the activity whose screen or ViewModel sent it, and no other window moves with it;
 * - any other event sent here directly (the app-wide senders, and the desktop app's one window)
 *   goes to every started collector.
 *
 * An event nobody it is meant for collects waits. A clear-stack event supersedes everything before
 * it, so it drops what is waiting, and the cap on waiting events never drops one. Events a collector
 * had not applied when it stopped (an `ON_STOP` that came between) wait again unless another
 * collector already has them.
 */
@Singleton
class NavigationHandlerImpl
@Inject
constructor() : NavigationHandler {
    /** An event, with the scoped handler it came from, or null for one that goes to everyone. */
    private class Pending(
        val origin: NavigationHandler?,
        val event: NavigationEvent,
    )

    private class Collector(
        val origin: NavigationHandler?,
        val channel: Channel<Pending>,
    )

    private val lock = Any()
    private val collectors = mutableListOf<Collector>()
    private val waiting = ArrayDeque<Pending>()

    /** Every event that goes to everyone. A [scoped] handler's collector gets those and its own. */
    override val navigationEvents: Flow<NavigationEvent> = eventsFor(null)

    /**
     * The collector is registered before the flow first suspends, so a caller that starts collecting
     * undispatched knows that every event sent from then on reaches it.
     */
    private fun eventsFor(origin: NavigationHandler?): Flow<NavigationEvent> = flow {
        val undelivered = mutableListOf<Pending>()
        val mine = Collector(origin, Channel(Channel.UNLIMITED) { pending -> synchronized(lock) { undelivered += pending } })
        synchronized(lock) {
            val iterator = waiting.iterator()
            while (iterator.hasNext()) {
                val pending = iterator.next()
                if (pending.origin == null || pending.origin === origin) {
                    mine.channel.trySend(pending)
                    iterator.remove()
                }
            }
            collectors += mine
        }
        try {
            for (pending in mine.channel) {
                // A collector cancelled since it took this one would drop it inside emit
                if (!currentCoroutineContext().isActive) {
                    synchronized(lock) { undelivered += pending }
                    break
                }
                emit(pending.event)
            }
        } finally {
            synchronized(lock) {
                collectors -= mine
                mine.channel.cancel()
                requeue(undelivered)
            }
        }
    }

    /**
     * Puts back what a stopped collector had not applied, in order. An event for everyone waits only
     * when no collector is left: the others were given it, and one started after it has looked at
     * the lock itself (`applyNavigationEvents`). A scoped one goes to another collector of its
     * handler, or waits for one.
     */
    private fun requeue(undelivered: List<Pending>) {
        val kept = undelivered.filter { pending ->
            if (pending.origin == null) return@filter collectors.isEmpty()
            val same = collectors.filter { it.origin === pending.origin }
            same.forEach { it.channel.trySend(pending) }
            same.isEmpty()
        }
        val lastClear = kept.indexOfLast { it.event is NavigationEvent.NavigateAndClearStack }
        // A clear-stack event among them came before whatever waits now, which it would have dropped otherwise
        waiting.addAll(0, if (lastClear < 0) kept else kept.subList(lastClear, kept.size))
        trimWaiting()
    }

    private fun send(event: NavigationEvent, origin: NavigationHandler?) {
        synchronized(lock) {
            val pending = Pending(origin.takeUnless { event is NavigationEvent.NavigateAndClearStack }, event)
            if (event is NavigationEvent.NavigateAndClearStack) waiting.clear()
            val targets = collectors.filter { pending.origin == null || it.origin === pending.origin }
            if (targets.isEmpty()) {
                waiting.addLast(pending)
                trimWaiting()
            } else {
                targets.forEach { it.channel.trySend(pending) }
            }
        }
    }

    /** Drops the oldest waiting events past the cap, never a clear-stack one: the login screen of a lock must arrive. */
    private fun trimWaiting() {
        while (waiting.size > WAITING_LIMIT) {
            val oldest = waiting.indexOfFirst { it.event !is NavigationEvent.NavigateAndClearStack }
            if (oldest < 0) return
            waiting.removeAt(oldest)
        }
    }

    /**
     * A handler for one activity's screens and ViewModels: its events reach only the collectors of
     * its own [NavigationHandler.navigationEvents], apart from [NavigationEvent.NavigateAndClearStack],
     * which goes to every collector. Call [forget] when the activity is gone for good.
     */
    fun scoped(): NavigationHandler = Scoped()

    /** Drops what waits for [handler], a [scoped] one whose activity has finished. */
    fun forget(handler: NavigationHandler) {
        synchronized(lock) { waiting.removeAll { it.origin === handler } }
    }

    override fun navigate(
        route: String,
        builder: NavOptionsBuilder.() -> Unit,
    ) {
        send(NavigationEvent.Navigate(route, builder), null)
    }

    override fun navigateUp() {
        send(NavigationEvent.NavigateUp, null)
    }

    override fun popUpTo(
        route: String,
        inclusive: Boolean,
    ) {
        send(NavigationEvent.PopUpTo(route, inclusive), null)
    }

    override fun navigateAndClearStack(route: String) {
        send(NavigationEvent.NavigateAndClearStack(route), null)
    }

    override fun returnToChat(route: String, leaving: String) {
        send(NavigationEvent.ReturnToChat(route, leaving), null)
    }

    private inner class Scoped : NavigationHandler {
        override val navigationEvents: Flow<NavigationEvent> = eventsFor(this)

        override fun navigate(
            route: String,
            builder: NavOptionsBuilder.() -> Unit,
        ) {
            send(NavigationEvent.Navigate(route, builder), this)
        }

        override fun navigateUp() {
            send(NavigationEvent.NavigateUp, this)
        }

        override fun popUpTo(
            route: String,
            inclusive: Boolean,
        ) {
            send(NavigationEvent.PopUpTo(route, inclusive), this)
        }

        override fun navigateAndClearStack(route: String) {
            send(NavigationEvent.NavigateAndClearStack(route), this)
        }

        override fun returnToChat(route: String, leaving: String) {
            send(NavigationEvent.ReturnToChat(route, leaving), this)
        }
    }
}

private const val WAITING_LIMIT = 64

/**
 * The screens that stand in front of the signed-in app: the PIN of a set-up install, and the start
 * of setup. Only [NavigationEvent.NavigateAndClearStack] takes one of them off the back stack.
 */
internal val GATE_ROUTES = setOf(Destinations.LOGIN, Destinations.WELCOME)

/**
 * Extension function to handle navigation events
 *
 * - [NavigationEvent.NavigateAndClearStack] empties the whole back stack, graph included, before
 *   it navigates. Popping to the graph's start destination would not do: once login or setup has
 *   cleared the stack to HOME, the start destination (LOGIN or WELCOME) is no longer on it, the pop
 *   finds nothing, and the app lock would leave HOME under the login screen, one Back press or
 *   notification tap away.
 * - [NavigationEvent.PopUpTo] never pops a gate ([GATE_ROUTES]). A pop that would take the login
 *   screen or welcome off the stack is ignored, so nothing but the PIN or the end of setup gets past
 *   them.
 */
fun NavController.handleNavigationEvent(event: NavigationEvent) {
    when (event) {
        is NavigationEvent.Navigate -> {
            navigate(event.route, event.builder)
        }
        is NavigationEvent.NavigateUp -> {
            navigateUp()
        }
        is NavigationEvent.PopUpTo -> {
            if (!popsGate(event)) popBackStack(event.route, event.inclusive)
        }
        is NavigationEvent.ReturnToChat -> {
            val chatBelow = runCatching { getBackStackEntry(Destinations.CHAT_ROUTE_WITH_MESSAGE) }.isSuccess
            navigate(event.route) {
                popUpTo(if (chatBelow) Destinations.CHAT_ROUTE_WITH_MESSAGE else event.leaving) { inclusive = !chatBelow }
                launchSingleTop = true
            }
        }
        is NavigationEvent.NavigateAndClearStack -> {
            navigate(event.route) {
                popUpTo(graph.id) {
                    inclusive = true
                }
            }
        }
    }
}

/**
 * Whether [event] could take a gate off the back stack. A gate is reached only as the start
 * destination, from welcome, or by [NavigationEvent.NavigateAndClearStack], and the login screen
 * leaves only by that event, so only setup screens and the login screen ever sit above a gate. A
 * pop can then remove one only while a gate is on screen, or by naming a gate as its inclusive
 * target.
 */
private fun NavController.popsGate(event: NavigationEvent.PopUpTo): Boolean = currentDestination?.route in GATE_ROUTES || (event.inclusive && event.route in GATE_ROUTES)
