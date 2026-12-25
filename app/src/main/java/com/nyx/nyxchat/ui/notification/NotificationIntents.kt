package com.nyx.nyxchat.ui.notification

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.nyx.nyxchat.ui.MainActivity
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where a tap on one of the app's notifications leads, after the PIN when the app is locked: the
 * list that shows what the notification announced.
 */
enum class NotificationRoute(internal val extra: String) {
    /** The Chats tab, for a chat's "New message" and "New connection". */
    CHAT_LIST("chat_list"),

    /** The Whistles tab, for "New message": the Chats tab lists no whistles. */
    WHISTLES("whistles"),

    /** One chat, for the "New message" of a phone that has one chat or of messages that all came from one. */
    CHAT("chat"),

    /**
     * The generic "New message", which names no chat: after the PIN the chat that holds the one unread
     * message opens, otherwise the Chats tab.
     */
    NEW_MESSAGE("new_message"),

    /** The Calls tab, for "Missed call". */
    CALLS("calls"),
}

/**
 * The `PendingIntent`s behind notification taps, and the check `MainActivity` makes on what it is
 * started with (`docs/protocols/push.md`).
 *
 * Each `PendingIntent` is explicit and immutable and starts `MainActivity` directly, with no
 * trampoline. Each route has a request code of its own, so updating one route's `PendingIntent`
 * never rewrites another's extras. Its routing extras carry a random token that this process mints
 * the first time it builds one and keeps in memory only. `MainActivity` is exported, so it acts on
 * routing extras only when they carry that token: forged extras, and an old notification from
 * before a process death, open the app the way a plain launch does (the PIN, then the chat list).
 * The backup reminder and a note's reminder are not routes: their taps go through the non-exported
 * [BackupReminderActivity] and [NoteReminderActivity].
 */
@Singleton
class NotificationIntents
@Inject
constructor(
    @ApplicationContext private val context: Context,
) {
    @Volatile
    private var token: String? = null

    /**
     * A tap that opens the Note to self chat at the note [messageId], through the non-exported
     * [NoteReminderActivity]. The id is the intent's data, so each note has a `PendingIntent` of its
     * own under one request code.
     */
    fun forNote(messageId: String): PendingIntent {
        val intent = Intent(context, NoteReminderActivity::class.java)
            .setData(Uri.fromParts(NoteReminderActivity.SCHEME, messageId, null))
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /** A tap that opens [route]. */
    fun forRoute(route: NotificationRoute): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_ROUTE, route.extra)
            .putExtra(EXTRA_TOKEN, mintedToken())
        return PendingIntent.getActivity(
            context,
            route.ordinal,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    /**
     * A tap that opens the chat [chat], by its internal id. It is a [NotificationRoute.CHAT]
     * route with the id as one more extra, so it carries the process token as the others do.
     */
    fun forChat(chat: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_ROUTE, NotificationRoute.CHAT.extra)
            .putExtra(EXTRA_CHAT, chat)
            .putExtra(EXTRA_TOKEN, mintedToken())
        return PendingIntent.getActivity(
            context,
            NotificationRoute.CHAT.ordinal,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    /** The chat a [NotificationRoute.CHAT] [intent] opens, or null when [routeOf] does not accept it. */
    fun chatOf(intent: Intent?): String? {
        if (routeOf(intent) != NotificationRoute.CHAT) return null
        return try {
            intent?.getStringExtra(EXTRA_CHAT)?.takeIf { it.isNotBlank() }
        } catch (e: RuntimeException) {
            null
        }
    }

    /**
     * The route [intent] asks for, or null for a plain launch: no routing extras, a token other than
     * this process's (or none minted yet), or extras that cannot be read.
     */
    fun routeOf(intent: Intent?): NotificationRoute? {
        val expected = token ?: return null
        val (route, presented) = try {
            intent?.getStringExtra(EXTRA_ROUTE) to intent?.getStringExtra(EXTRA_TOKEN)
        } catch (e: RuntimeException) {
            // MainActivity is exported: another app can hand it extras that do not unparcel.
            return null
        }
        if (presented == null || !MessageDigest.isEqual(presented.toByteArray(), expected.toByteArray())) {
            if (route != null) Logger.i(TAG, "Notification route without this process's token: a plain launch")
            return null
        }
        return NotificationRoute.entries.firstOrNull { it.extra == route }
    }

    private fun mintedToken(): String = token ?: synchronized(this) {
        token ?: ByteArray(TOKEN_BYTES)
            .also(SecureRandom()::nextBytes)
            .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
            .also { token = it }
    }

    internal companion object {
        const val EXTRA_ROUTE = "com.nyx.nyxchat.notification.ROUTE"
        const val EXTRA_TOKEN = "com.nyx.nyxchat.notification.TOKEN"
        const val EXTRA_CHAT = "com.nyx.nyxchat.notification.CHAT"

        private const val TAG = "NotificationIntents"

        private const val TOKEN_BYTES = 32
    }
}
