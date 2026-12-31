package com.nyx.nyxchat.ui.notification

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.notification.IncomingNotificationsClearer
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.notification.PushRingNotices
import com.nyx.nyxchat.domain.notification.WakeNotifier
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.ui.StartedActivities
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [IncomingNotifier] over the platform's notifications (`docs/protocols/push.md`, "What a woken app does"), the
 * [WakeNotifier] of push wakes, the [PushRingNotices] that withhold one beside a ring, and the [IncomingNotificationsClearer] that takes
 * them back.
 *
 * A chat message, a whistle message and an unreadable wake share one id, one group and one
 * notification, so nothing a notification listener sees tells them apart; every other
 * [NotificationKind] has a notification and id of its own on the messages channel, with one fixed
 * text in the language the user picked ([AppLanguageStrings]) and nothing else: no sender, no
 * conversation, no organisation, no count. A new arrival of a kind replaces that kind's
 * notification, so the shade holds at most one per kind. It alerts when it appears, and an update
 * alerts again at most once per [REALERT_INTERVAL_MS]; in between it updates silently. The tap
 * opens, through [NotificationIntents], the list that shows the kind: the chat list for a chat
 * message or a connection, the Whistles tab for a whistle message, except that the one chat every
 * unseen message came from is opened itself, by its internal id. The notifications stay until
 * they are tapped, the user swipes them away, or [clearIncoming] runs for their kind.
 *
 * A stored arrival posts nothing while the app is in the foreground ([ProcessLifecycleOwner] at
 * least STARTED), unless only a call's window is, which shows no messages: then it posts silently. A wake posts silently in the
 * foreground either way ([notifyWake]). A wake shares each kind's
 * notification with the stored arrivals, and a wake the app cannot read posts
 * [NotificationKind.MESSAGE], the neutral "New message", which opens the chat list. Nothing is
 * posted without the user's permission. Safe from any thread.
 */
@Singleton
class SystemIncomingNotifier internal constructor(
    private val context: Context,
    private val intents: NotificationIntents,
    private val strings: AppLanguageStrings,
    private val isInForeground: () -> Boolean,
    private val onlyCallShows: () -> Boolean,
    private val elapsedRealtime: () -> Long,
    private val wallClock: () -> Long,
) : IncomingNotifier,
    WakeNotifier,
    PushRingNotices,
    IncomingNotificationsClearer {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        intents: NotificationIntents,
        strings: AppLanguageStrings,
    ) : this(
        context = context,
        intents = intents,
        strings = strings,
        isInForeground = { ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) },
        onlyCallShows = StartedActivities::onlyCall,
        elapsedRealtime = SystemClock::elapsedRealtime,
        wallClock = System::currentTimeMillis,
    )

    /** When each kind last alerted, on [elapsedRealtime]'s clock. Memory only, like the token. */
    private val lastAlertAt = mutableMapOf<NotificationKind, Long>()

    /**
     * Which of the kinds that share one notification are unseen, so that clearing one leaves the
     * notification while another waits. Memory only and under the lock on [lastAlertAt]: the
     * system sees one id, one group and one text whatever the kinds.
     */
    private val unseen = mutableSetOf<NotificationKind>()

    /** The one chat every unseen message arrival came from, and whether some came from another chat or named none. Memory only, under the same lock. */
    private var openChat: String? = null
    private var severalChats = false

    /** When a stored arrival last posted the shared notification, which then is about a message this phone has. Memory only, under the same lock. */
    private var storedAt = 0L

    /** Since when the ring of a push is up, and the kinds of the shared notification withheld beside it. Memory only, under the same lock. */
    private var ringSince: Long? = null
    private val withheld = mutableSetOf<NotificationKind>()

    override fun notifyIncoming(kind: NotificationKind) = postIncoming(kind, null)

    override fun notifyChatIncoming(chat: String) = postIncoming(NotificationKind.CHAT, chat)

    override fun notifyLate(kind: NotificationKind) = postIncoming(kind, null, quiet = true)

    private fun postIncoming(kind: NotificationKind, chat: String?, quiet: Boolean = false) {
        try {
            val inCall = onlyCallShows()
            if ((isInForeground() && !inCall) || !canPost()) return
            synchronized(lastAlertAt) {
                val alert = !inCall && !quiet && shouldAlert(kind)
                trackChat(kind, chat)
                NotificationManagerCompat.from(context).notify(kind.notificationId, build(kind, alert, silent = inCall || quiet))
                unseen += kind
                if (kind.notificationId == MESSAGE_NOTIFICATION_ID) storedAt = wallClock()
            }
        } catch (e: SecurityException) {
            // The permission was revoked between the check and the post.
            Logger.w(TAG, "Notification not posted: permission revoked")
        } catch (e: RuntimeException) {
            // The inbound handler that called this goes on to its receipt either way. The type
            // only: a throwable passed to Logger skips its sanitiser.
            Logger.w(TAG, "Notification not posted: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Posts the notification of each of [kinds], every time, duplicates included. In the
     * foreground it posts silently and leaves the alert interval as it is; outside it, each alerts
     * as a stored arrival of its kind does.
     */
    override fun notifyWake(kinds: Set<NotificationKind>) = postWake(kinds, null)

    override fun notifyChatWake(chat: String) = postWake(setOf(NotificationKind.CHAT), chat)

    override fun notifyQuietWake(kinds: Set<NotificationKind>) = postWake(kinds, null, quiet = true)

    private fun postWake(kinds: Set<NotificationKind>, chat: String?, quiet: Boolean = false) {
        try {
            if (!canPost()) return
            val foreground = isInForeground()
            synchronized(lastAlertAt) {
                val beside = if (ringSince == null) emptySet() else kinds.filterTo(mutableSetOf()) { it.notificationId == MESSAGE_NOTIFICATION_ID }
                withheld += beside
                (kinds - beside).forEach { kind ->
                    val alert = !foreground && !quiet && shouldAlert(kind)
                    trackChat(kind, chat)
                    NotificationManagerCompat.from(context).notify(kind.notificationId, build(kind, alert, silent = foreground || quiet))
                    unseen += kind
                }
            }
        } catch (e: SecurityException) {
            Logger.w(TAG, "Wake notification not posted: permission revoked")
        } catch (e: RuntimeException) {
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.w(TAG, "Wake notification not posted: ${e.javaClass.simpleName}")
        }
    }

    /**
     * The wake and the ring may each have started a process of its own, so how old the notification is comes from the notification: it
     * keeps the time of its first post ([whenOf]), and one that stood before the call is about something else.
     */
    override fun pushRingStarted() = guarded {
        val now = wallClock()
        ringSince = now
        val postedAt = shownNotification(NotificationKind.MESSAGE)?.notification?.`when` ?: return@guarded
        if (now - postedAt !in 0..WAKE_BEFORE_RING_MS || storedAt >= postedAt) return@guarded
        NotificationManagerCompat.from(context).cancel(MESSAGE_NOTIFICATION_ID)
        val kinds = unseen.filter { it.notificationId == MESSAGE_NOTIFICATION_ID }.ifEmpty { listOf(NotificationKind.MESSAGE) }
        unseen -= kinds.toSet()
        lastAlertAt -= kinds.toSet()
        forgetChat()
        withheld += kinds
    }

    override fun pushRingOver(opened: Boolean) = guarded {
        val since = ringSince ?: return@guarded
        ringSince = null
        val kinds = withheld.toSet()
        withheld.clear()
        if (kinds.isNotEmpty() && !opened && !missedCallSince(since)) notifyQuietWake(kinds)
    }

    private fun missedCallSince(since: Long): Boolean = context.getSystemService(NotificationManager::class.java)?.activeNotifications.orEmpty()
        .any { it.notification.category == NotificationCompat.CATEGORY_MISSED_CALL && it.notification.`when` >= since }

    private fun guarded(block: () -> Unit) {
        try {
            synchronized(lastAlertAt, block)
        } catch (e: RuntimeException) {
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.w(TAG, "Notifications beside a ring not settled: ${e.javaClass.simpleName}")
        }
    }

    /** Notifications allowed, and the messages channel, where every wake posts, not set to off. */
    override fun canShowMessageWakes(): Boolean = try {
        val channel = NotificationManagerCompat.from(context).getNotificationChannel(NotificationChannelSpec.MESSAGES.id)
        canPost() && channel?.importance != NotificationManager.IMPORTANCE_NONE
    } catch (e: RuntimeException) {
        Logger.w(TAG, "Notification state unreadable: ${e.javaClass.simpleName}")
        false
    }

    override fun canShowRing(): Boolean = try {
        val channel = NotificationManagerCompat.from(context).getNotificationChannel(NotificationChannelSpec.CALLS_INCOMING.id)
        canPost() && channel?.importance != NotificationManager.IMPORTANCE_NONE
    } catch (e: RuntimeException) {
        Logger.w(TAG, "Notification state unreadable: ${e.javaClass.simpleName}")
        false
    }

    /** Cancels the ids of [kinds] only: call, missed-call and transfer notifications share the registry. */
    override fun clearIncoming(kinds: Set<NotificationKind>) {
        try {
            synchronized(lastAlertAt) {
                withheld -= kinds
                val manager = NotificationManagerCompat.from(context)
                kinds.forEach { kind ->
                    unseen -= kind
                    lastAlertAt.remove(kind)
                    // A shared id goes only with its last unseen kind
                    if (unseen.none { it.notificationId == kind.notificationId }) {
                        manager.cancel(kind.notificationId)
                        if (kind.notificationId == MESSAGE_NOTIFICATION_ID) forgetChat()
                    }
                }
            }
        } catch (e: RuntimeException) {
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.w(TAG, "Notifications not cleared: ${e.javaClass.simpleName}")
        }
    }

    override fun showingSince(kind: NotificationKind): Long? = try {
        shownNotification(kind)?.takeIf { synchronized(lastAlertAt) { kind in unseen } }?.notification?.`when`
    } catch (e: RuntimeException) {
        Logger.w(TAG, "Notification state unreadable: ${e.javaClass.simpleName}")
        null
    }

    override fun forgetAlerts() {
        synchronized(lastAlertAt) { lastAlertAt.clear() }
    }

    private fun canPost(): Boolean {
        val permitted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        return permitted && NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    /**
     * Whether this post of [kind] alerts. A kind whose notification is not showing alerts in any
     * case; one that is showing alerts again only once [REALERT_INTERVAL_MS] has passed since it
     * last did, or when nothing is known of its last alert ([forgetAlerts]). Called under the lock
     * on [lastAlertAt].
     */
    private fun shouldAlert(kind: NotificationKind): Boolean {
        val now = elapsedRealtime()
        val showing = shownNotification(kind) != null
        val last = lastAlertAt[kind]
        val alert = !showing || last == null || now - last >= REALERT_INTERVAL_MS
        if (alert) lastAlertAt[kind] = now
        return alert
    }

    /**
     * Which chat the shared message notification leads to. A chat or wake arrival that names its
     * chat sets it; a second chat, or an arrival that names none, leaves the notification to open
     * the list. Called under the lock on [lastAlertAt], before the post.
     */
    private fun trackChat(kind: NotificationKind, chat: String?) {
        if (kind.notificationId != MESSAGE_NOTIFICATION_ID || kind == NotificationKind.WHISTLE) return
        if (shownNotification(kind) == null) forgetChat()
        when {
            chat == null -> severalChats = true
            openChat == null -> openChat = chat
            openChat != chat -> severalChats = true
        }
    }

    private fun forgetChat() {
        openChat = null
        severalChats = false
    }

    private fun shownNotification(kind: NotificationKind): StatusBarNotification? = context.getSystemService(NotificationManager::class.java)
        ?.activeNotifications
        ?.firstOrNull { it.id == kind.notificationId }

    /** Do Not Disturb is absolute: under any filter but ALL a notification is silent, whatever exceptions the user allowed. */
    private fun doNotDisturbOff(): Boolean = context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL

    // The visibility comes from the channel's spec: the text is fixed, so the lock screen may show
    // all of it.
    private fun build(kind: NotificationKind, alert: Boolean, silent: Boolean = false): Notification = NotificationChannelSpec.MESSAGES.builder(context)
        .setSmallIcon(R.drawable.logo)
        .setContentTitle(strings.getString(kind.textRes))
        .setContentIntent(contentIntent(kind))
        .setAutoCancel(true)
        .setOnlyAlertOnce(!alert)
        .setGroup(kind.groupKey)
        .setCategory(NotificationCompat.CATEGORY_MESSAGE)
        .setPriority(NotificationCompat.PRIORITY_DEFAULT)
        .setAllowSystemGeneratedContextualActions(false)
        .setSilent(silent || !doNotDisturbOff())
        .setWhen(whenOf(kind))
        .build()

    private fun contentIntent(kind: NotificationKind): PendingIntent {
        val chat = openChat
        val route = when {
            kind == NotificationKind.WHISTLE || NotificationKind.WHISTLE in unseen -> NotificationRoute.WHISTLES
            kind.notificationId == MESSAGE_NOTIFICATION_ID && chat != null && !severalChats -> NotificationRoute.CHAT
            kind.notificationId == MESSAGE_NOTIFICATION_ID -> NotificationRoute.NEW_MESSAGE
            else -> kind.route
        }
        Logger.i(TAG, "Notification posted with route ${route.extra}")
        return if (route == NotificationRoute.CHAT && chat != null) intents.forChat(chat) else intents.forRoute(route)
    }

    /** A kind's notification keeps the time of its first post while it shows, which is what [showingSince] reports. */
    private fun whenOf(kind: NotificationKind): Long = shownNotification(kind)?.notification?.`when` ?: wallClock()

    private val NotificationKind.notificationId: Int
        get() = when (this) {
            NotificationKind.CHAT, NotificationKind.WHISTLE, NotificationKind.MESSAGE -> MESSAGE_NOTIFICATION_ID
            NotificationKind.CONNECTION -> CONNECTION_NOTIFICATION_ID
            NotificationKind.REACTION -> REACTION_NOTIFICATION_ID
        }

    /** The list that shows what the kind announces; the Chats tab lists no whistles. */
    private val NotificationKind.route: NotificationRoute
        get() = when (this) {
            NotificationKind.CHAT, NotificationKind.CONNECTION, NotificationKind.MESSAGE, NotificationKind.REACTION -> NotificationRoute.CHAT_LIST
            NotificationKind.WHISTLE -> NotificationRoute.WHISTLES
        }

    @get:StringRes
    private val NotificationKind.textRes: Int
        get() = when (this) {
            // The neutral text, the same for a chat, a whistle and an unreadable wake: nothing on
            // the lock screen or in the shade says the phone holds a whistle
            NotificationKind.CHAT, NotificationKind.WHISTLE, NotificationKind.MESSAGE -> R.string.notification_new_message
            NotificationKind.CONNECTION -> R.string.notification_connection
            NotificationKind.REACTION -> R.string.notification_reaction_body
        }

    private val NotificationKind.groupKey: String
        get() = when (this) {
            NotificationKind.CHAT, NotificationKind.WHISTLE, NotificationKind.MESSAGE -> "${GROUP_PREFIX}message"
            else -> "$GROUP_PREFIX${name.lowercase()}"
        }

    private companion object {
        const val TAG = "IncomingNotifier"

        /**
         * One id for the three kinds that read "New message", so that nothing a notification
         * listener sees tells a chat from a whistle or an unreadable wake (`docs/protocols/push.md`,
         * "What a woken app does"). Which of them are unseen is [unseen], in memory only.
         */
        const val MESSAGE_NOTIFICATION_ID = 1001
        const val CONNECTION_NOTIFICATION_ID = 1003
        const val REACTION_NOTIFICATION_ID = 1005

        const val GROUP_PREFIX = "com.nyx.nyxchat.notification."

        /** How long before the ring of a call the wake of its start can have been posted: the two leave up to 3 s apart, and each has a way of its own. */
        const val WAKE_BEFORE_RING_MS = 8_000L

        /** An update to a kind's showing notification alerts at most once in this long. */
        const val REALERT_INTERVAL_MS = 30 * 60 * 1000L
    }
}
