package com.nyx.nyxchat.domain.tor.usecase

import com.nyx.nyxchat.domain.devices.AccountDevice
import com.nyx.nyxchat.domain.devices.LinkedDevices
import com.nyx.nyxchat.domain.push.repository.PushRegistrationRepository
import com.nyx.nyxchat.domain.sync.PrivacyLevelFollower
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import com.nyx.nyxchat.domain.wake.usecase.SetStayConnectedUseCase
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/** How a change of the [PrivacyLevel] ended. */
enum class PrivacyLevelResult {
    /** The level is in force and stored. */
    APPLIED,

    /** The level is in force for this run of the app, but could not be stored: a restart would not keep it. */
    NOT_SAVED,

    /** A lowering that could not be stored: the level stays as it was. */
    NOT_CHANGED,

    /** What the level carries along could not be done, so the level was put back as it was. */
    FAILED,
}

/**
 * Moves to a [PrivacyLevel] and runs what the level carries: the route (Tor on or off), the
 * push transport, which the Maximum level switches off and the others choose from what the phone has,
 * and staying connected, which only the Maximum level does. The route moves first, so the unregister
 * of a push that goes off leaves over Tor; leaving the Maximum level stores the level first.
 *
 * A level is never left half applied: when the push or the wake stream cannot be moved, the level goes
 * back to the one before ([PrivacyLevelResult.FAILED]).
 *
 * One change runs at a time, whoever asks: the use case is a singleton and every change holds a lock
 * from reading the level it leaves to the last thing it carries along. [switching] is on while one
 * runs or waits.
 *
 * A linked device cannot lower the level: the account's level is its floor ([PrivacyLevelResult.NOT_CHANGED]).
 *
 * A call never goes through here: it neither reads nor writes the level, and never moves the push.
 */
@Singleton
class SetPrivacyLevelUseCase @Inject constructor(
    private val routes: MediatorRouteRepository,
    private val pushRegistration: PushRegistrationRepository,
    private val setStayConnected: SetStayConnectedUseCase,
    private val sync: dagger.Lazy<SentSync> = dagger.Lazy { SentSync.None },
    private val devices: dagger.Lazy<LinkedDevices> = dagger.Lazy { MainDevice },
) : PrivacyLevelFollower {
    private val lock = Mutex()
    private val waiting = MutableStateFlow(0)

    /** The level in force now. */
    override val level: PrivacyLevel get() = routes.privacyLevel.value

    /** Whether a change of the level runs or waits for one that runs. */
    val switching: Flow<Boolean> = waiting.map { it > 0 }.distinctUntilChanged()

    /** The person's own change of the level, from Settings. The account's other devices are told of it. */
    suspend operator fun invoke(target: PrivacyLevel): PrivacyLevelResult = checkNotNull(changeByThePerson(level, target) { change(target) })

    /**
     * As [invoke], for a tap that was offered at [expected]: the level is compared once no other change can
     * land, so one that did in between stands. Null when it did.
     */
    suspend fun ifStill(expected: PrivacyLevel, target: PrivacyLevel): PrivacyLevelResult? = changeByThePerson(expected, target) {
        if (level == expected) change(target) else null
    }

    private suspend fun changeByThePerson(from: PrivacyLevel, target: PrivacyLevel, step: suspend () -> PrivacyLevelResult?): PrivacyLevelResult? {
        // The account's level is the floor of a linked device: it takes a raise, and the main device is where a lowering is made
        if (target.ordinal < from.ordinal && !devices.get().isMain()) return PrivacyLevelResult.NOT_CHANGED
        val result = serialized(step)
        if (from != target && (result == PrivacyLevelResult.APPLIED || result == PrivacyLevelResult.NOT_SAVED)) sync.get().settingsChanged(level = target.name.lowercase(Locale.ROOT))
        return result
    }

    /** A raise another device of the account made, taken over here: it is not told back. */
    override suspend fun takeOver(target: PrivacyLevel): PrivacyLevelResult = serialized { change(target) }

    private suspend fun <T> serialized(block: suspend () -> T): T {
        waiting.update { it + 1 }
        try {
            return lock.withLock { block() }
        } finally {
            waiting.update { it - 1 }
        }
    }

    private suspend fun change(target: PrivacyLevel): PrivacyLevelResult {
        val from = routes.privacyLevel.value
        if (from == target) return PrivacyLevelResult.APPLIED
        if (target < from) return move(from, target)
        // Under way from here, so no ring dismiss is posted or asked for; a mediator told this phone takes one is told otherwise first
        routes.setRaisePending(true)
        return try {
            pushRegistration.withdrawRingDismiss()
            move(from, target)
        } finally {
            routes.setRaisePending(false)
        }
    }

    private suspend fun move(from: PrivacyLevel, target: PrivacyLevel): PrivacyLevelResult {
        val stored = routes.setPrivacyLevel(target)
        // An unstored raise holds for this run of the app; any other unstored change left the level as it was
        if (!stored && routes.privacyLevel.value != target) return PrivacyLevelResult.NOT_CHANGED
        return try {
            carryAlong(from, target)
            if (stored) PrivacyLevelResult.APPLIED else PrivacyLevelResult.NOT_SAVED
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "The level was not carried along (${e.javaClass.simpleName}), going back")
            routes.setPrivacyLevel(from)
            PrivacyLevelResult.FAILED
        }
    }

    private suspend fun carryAlong(from: PrivacyLevel, target: PrivacyLevel) {
        pushRegistration.selectTransport()
        if (target.maxAnonymity != from.maxAnonymity) setStayConnected(target.maxAnonymity)
    }

    private object MainDevice : LinkedDevices {
        override fun observe() = emptyFlow<List<AccountDevice>>()

        override suspend fun isMain() = true
    }

    private companion object {
        const val TAG = "SetPrivacyLevel"
    }
}
