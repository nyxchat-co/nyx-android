package com.nyx.nyxchat.data.notification

import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.push.PushStateStore
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.notification.WakeHintsKeeper
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What a message wake may know about the chats (`docs/protocols/push.md`, "What a woken app does"),
 * kept in the push state because a wake opens no database. A wake names no chat, so it can be
 * silenced only when every chat that can wake this phone is muted, and it can open a chat only when
 * there is one.
 *
 * Open while the app is, [keepFresh] follows the conversations and rewrites [PushState.quietUntilMs]
 * and [PushState.soleChat] at each change, so a mute reaches the push path as soon as it is made.
 * Only a time and one internal chat id are stored: no DID, no name, no count.
 */
@Singleton
class WakeHints @Inject constructor(
    private val store: PushStateStore,
    private val conversations: ConversationDao,
    @ApplicationScope private val scope: CoroutineScope,
) : WakeHintsKeeper {
    private var job: Job? = null

    /** Follows the conversations until the database closes; a second call while it runs does nothing. */
    @Synchronized
    override fun keepFresh() {
        if (job?.isActive == true) return
        job = scope.launch {
            try {
                conversations.getActiveConversationsIncludingHidden().collect { write(of(it, System.currentTimeMillis())) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The app lock closes the database under the flow; the next unlock starts it again. The type only.
                Logger.w(TAG, "Wake hints not followed: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun write(hint: Hint) {
        try {
            store.update { it.copy(quietUntilMs = hint.quietUntilMs, soleChat = hint.soleChat) }
        } catch (e: IOException) {
            Logger.w(TAG, "Wake hints not written")
        }
    }

    internal data class Hint(val quietUntilMs: Long, val soleChat: String?)

    internal companion object {
        private const val TAG = "WakeHints"

        /**
         * The hints [rows] give at [now]. A chat can wake this phone while it is a live direct chat or
         * group that is not blocked and not muted for good, which is advertised without a wake.
         */
        fun of(rows: List<ConversationEntity>, now: Long): Hint {
            val waking = rows.filter {
                (it.type == ConversationType.DIRECT.name || it.type == ConversationType.GROUP.name) &&
                    it.status == ConversationStatus.ACTIVE.name &&
                    !it.blocked &&
                    it.mutedUntil != Conversation.MUTED_ALWAYS
            }
            val muted = waking.mapNotNull { row -> row.mutedUntil?.takeIf { it > now } }
            val quiet = if (waking.isNotEmpty() && muted.size == waking.size) muted.min() else 0L
            // From the visible chats only: a hidden chat must not show in the state, and a group's id is
            // shared with its members, so only a direct chat's own id may name a chat
            val sole = waking.filterNot { it.isHidden }.singleOrNull()?.takeIf { it.type == ConversationType.DIRECT.name }
            return Hint(quiet, sole?.id)
        }
    }
}
