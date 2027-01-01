package com.nyx.nyxchat.domain.tor.usecase

import com.nyx.nyxchat.domain.devices.AccountDevice
import com.nyx.nyxchat.domain.devices.LinkedDevices
import com.nyx.nyxchat.domain.devices.MainDeviceLevel
import com.nyx.nyxchat.domain.devices.RelinkOnRaise
import com.nyx.nyxchat.domain.push.repository.PushRegistrationRepository
import com.nyx.nyxchat.domain.sync.PrivacyLevelFollower
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.domain.tor.LevelChange
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import com.nyx.nyxchat.domain.wake.usecase.SetStayConnectedUseCase
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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

    /** A linked device asked to go below its main device's level, or does not know that level: nothing was changed. */
    BELOW_MAIN,
    ;

    /** A takeover that ended so has yet to be made: the level is not in force, or a restart would not keep it. */
    val leftUndone: Boolean get() = this == NOT_SAVED || this == NOT_CHANGED || this == FAILED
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
 * A linked device goes no lower than its main device, as far as that one has told ([MainDeviceLevel]); below it, or while it has
 * told nothing, the answer is [PrivacyLevelResult.BELOW_MAIN]. Its raise is sent to the main device, its lowering to nobody.
 *
 * A main device that moves to Maximum with the person's yes also unlinks the devices that were linked below it ([RelinkOnRaise]): the
 * yes is noted before the change, the devices go only once the level is in force, and a change that failed unlinks nothing.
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
    private val mainLevel: dagger.Lazy<MainDeviceLevel> = dagger.Lazy { NothingTold },
    private val relink: dagger.Lazy<RelinkOnRaise> = dagger.Lazy { RelinkOnRaise.None },
) : PrivacyLevelFollower,
    LevelChange {
    private val lock = Mutex()
    private val waiting = MutableStateFlow(0)

    /** The level in force now. */
    override val level: PrivacyLevel get() = routes.privacyLevel.value

    /** Whether a change of the level runs or waits for one that runs. */
    val switching: Flow<Boolean> = waiting.map { it > 0 }.distinctUntilChanged()

    /** [switching] as it is now. */
    override val isSwitching: Boolean get() = waiting.value > 0

    /**
     * The person's own change of the level, from Settings. The account's other devices are told of it, but not of a linked device's
     * lowering. [unlink] are the devices the person agreed to unlink with a move to Maximum.
     */
    suspend operator fun invoke(target: PrivacyLevel, unlink: List<String> = emptyList()): PrivacyLevelResult = checkNotNull(changeByThePerson(level, target, unlink))

    /** The person's yes, given once Maximum is in force, to unlinking [ownDeviceIds]. */
    suspend fun unlinkAtMaximum(ownDeviceIds: List<String>) = serialized {
        relink.get().owe(ownDeviceIds)
        finishRelink()
    }

    /**
     * As [invoke], for a tap that was offered at [expected]: the level is compared once no other change can
     * land, so one that did in between stands. Null when it did.
     */
    suspend fun ifStill(expected: PrivacyLevel, target: PrivacyLevel): PrivacyLevelResult? = changeByThePerson(expected, target, stands = { level == expected })

    /** Whether this is a linked device for which [target] is lower than both its level and what it may go down to. */
    suspend fun isBelowMain(target: PrivacyLevel): Boolean = target < level && !devices.get().isMain() && !mainAllows(target)

    private fun mainAllows(target: PrivacyLevel): Boolean = mainLevel.get().level?.let { target >= it } == true

    /** Null when the change no longer [stands] once no other one can land. */
    private suspend fun changeByThePerson(
        from: PrivacyLevel,
        target: PrivacyLevel,
        unlink: List<String> = emptyList(),
        stands: () -> Boolean = { true },
    ): PrivacyLevelResult? = serialized {
        val main = devices.get().isMain()
        if (!main && target < level && !mainAllows(target)) return@serialized PrivacyLevelResult.BELOW_MAIN
        if (!stands()) return@serialized null
        val raise = target > level
        // The person's choice on the main device is the later word than a raise still owed to a linked device. Let go before the change:
        // a process that ends while it is carried along must not leave the raise to the next settle
        if (main && from != target) mainLevel.get().untaken = null
        // Noted before the change: a process that ends between the two leaves the unlink to the next settle
        if (main && target.maxAnonymity && unlink.isNotEmpty()) relink.get().owe(unlink)
        val result = change(target)
        // An unsaved raise may be gone at the next start: what it was to unlink waits for the settle that finds it in force
        if (main && result != PrivacyLevelResult.NOT_SAVED) finishRelink()
        val inForce = result == PrivacyLevelResult.APPLIED || result == PrivacyLevelResult.NOT_SAVED
        // A linked device's lowering is its own matter: the main device takes raises only
        if (inForce && (if (main) from != target else raise)) tell(target, main)
        result
    }

    private suspend fun tell(target: PrivacyLevel, main: Boolean) = withContext(NonCancellable) {
        val rev = send(target)
        if (!main && rev != null) mainLevel.get().raisedHere(target, rev)
    }

    /** A raise another device of the account made, taken over here: it is not told back. */
    override suspend fun takeOver(target: PrivacyLevel): PrivacyLevelResult = serialized { taken(target) }

    override suspend fun tellInForce() {
        serialized { tellByItself() }
    }

    override suspend fun settle() {
        serialized {
            if (devices.get().isMain()) {
                mainLevel.get().untaken?.let { taken(it) }
                if (sync.get().toldLevel() != nameOf(level)) tellByItself()
                finishRelink()
            } else {
                mainLevel.get().level?.takeIf { it > level }?.let { change(it) }
            }
        }
    }

    /** What could not be unlinked stays noted for the next settle, and the change of the level it came with stands. */
    private suspend fun finishRelink() {
        try {
            relink.get().finish()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "A device was not unlinked (${e.javaClass.simpleName})")
        }
    }

    /** [takeOver] under the lock. A main device keeps what it could not take, so that [settle] tries it again. */
    private suspend fun taken(target: PrivacyLevel): PrivacyLevelResult {
        val result = when {
            target > level -> change(target)
            // A guess is held by nothing: the stored level may read as a lower one at the next start
            routes.isLevelGuessed -> PrivacyLevelResult.NOT_SAVED
            // In force already, perhaps by a raise that could not be written
            routes.storeRaise() -> PrivacyLevelResult.APPLIED
            else -> PrivacyLevelResult.NOT_SAVED
        }
        if (devices.get().isMain()) {
            val owed = mainLevel.get().untaken
            if (result.leftUndone) {
                mainLevel.get().untaken = maxOf(target, owed ?: target)
            } else if (owed != null && owed <= level) {
                mainLevel.get().untaken = null
            }
        }
        return result
    }

    /** A guessed level is Maximum, and telling it would take every linked device there for good. */
    private suspend fun tellByItself() {
        if (!routes.isLevelGuessed) sync.get().levelByItself(nameOf(level))
    }

    private suspend fun send(level: PrivacyLevel): Long? = sync.get().settingsChanged(level = nameOf(level))

    private fun nameOf(level: PrivacyLevel) = level.name.lowercase(Locale.ROOT)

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

    private object NothingTold : MainDeviceLevel {
        override val level: PrivacyLevel? = null

        override fun remember(level: PrivacyLevel, rev: Long) = false

        override fun raisedHere(level: PrivacyLevel, rev: Long) = Unit

        override fun forget() = Unit
    }

    private companion object {
        const val TAG = "SetPrivacyLevel"
    }
}
