package com.nyx.nyxchat.domain.reminder

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Follows the session: while a PIN has opened it, every change of the notes' reminders, of the
 * chat's mute and every reminder that fires goes through [Reminders.sync]. A deleted note, a deleted
 * chat and a restored backup reach the alarms this way. The alarms stay armed when the app locks.
 */
@Singleton
class ReminderCoordinator @Inject constructor(
    private val auth: AuthenticationStateManager,
    private val repository: dagger.Lazy<ReminderRepository>,
    private val reminders: Reminders,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val started = AtomicBoolean(false)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            combine(auth.isAuthenticated, auth.isLocked) { authenticated, locked -> authenticated && !locked }
                .distinctUntilChanged()
                .collectLatest { open -> if (open) followSession() }
        }
    }

    private suspend fun followSession() {
        try {
            auth.waitUntilSessionOpen()
            val source = repository.get()
            combine(source.observeReminders(), source.observeMutedUntil(), source.observeHidden(), reminders.fired.onStart { emit(Unit) }) { rows, muted, hidden, _ -> Triple(rows, muted, hidden) }
                .collectLatest { (rows, muted, hidden) -> reminders.sync(rows, muted, hidden) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Reminders not followed: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "Reminders"
    }
}
