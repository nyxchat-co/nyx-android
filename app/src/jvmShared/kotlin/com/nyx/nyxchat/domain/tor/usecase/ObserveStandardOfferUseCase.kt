package com.nyx.nyxchat.domain.tor.usecase

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.devices.LinkedDevices
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.model.NetworkStatus
import com.nyx.nyxchat.domain.repository.NetworkConnectivityRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.model.StandardOffer
import com.nyx.nyxchat.domain.tor.model.TorFailure
import com.nyx.nyxchat.domain.tor.model.TorState
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import com.nyx.nyxchat.domain.tor.repository.TorRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/**
 * What the offer of Standard is decided by, as read at one moment. [roundFailed] is a full round of
 * Tor's routes that all failed; [clockFault] is the mediator's frames failing the time check, and
 * [tor] may say the same of Tor.
 */
internal data class OfferReading(
    val sessionOpen: Boolean = false,
    val level: PrivacyLevel = PrivacyLevel.STANDARD,
    val connected: Boolean = false,
    val dialling: Boolean = false,
    val online: Boolean = false,
    val foreground: Boolean = false,
    val roundFailed: Boolean = false,
    val tor: TorState = TorState.Off,
    val clockFault: Boolean = false,
)

/**
 * How long Tor has not connected since the main socket last authenticated. Unlike the debt of the
 * connection strip it is not paid back: an authenticated socket ends it, and so do a lock and a level
 * without Tor. It stands still in the background, with no network, while nothing dials and while Tor
 * is connected: a server that stays silent over a working Tor, or is made to, brings up nothing.
 *
 * Once it reaches its limit the offer stays [due] for as long as the wait for the socket goes on,
 * whatever Tor and its routes do next, so it does not close under the person's finger. "Keep waiting"
 * holds it back until the socket has authenticated once, across a lock too, and the second one of a
 * process for good.
 *
 * Pure: [after] steps it with a reading and the time it was read at, on any clock that never runs
 * backwards.
 */
internal data class OfferWait(
    val reading: OfferReading = OfferReading(),
    val atMs: Long = 0,
    val waitedMs: Long = 0,
    val due: Boolean = false,
    val keptWaiting: Boolean = false,
    val keeps: Int = 0,
    val torClockWrong: Boolean = false,
) {
    private val waiting: Boolean
        get() = with(reading) { sessionOpen && level.torForAll && dialling && !connected && online && foreground }

    private val counting: Boolean get() = waiting && reading.tor != TorState.Connected

    /** The level to make the offer at, or null while there is none to make. */
    val offeredAt: PrivacyLevel?
        get() = reading.level.takeIf {
            waiting && due && !keptWaiting && keeps < AppConstants.Mediator.ONION_OFFER_KEEPS && !torClockWrong && !reading.clockFault
        }

    /** The person chose to wait. Two taps on one sheet are one. */
    fun keepWaiting(): OfferWait = if (keptWaiting) this else copy(keptWaiting = true, keeps = keeps + 1)

    /** How long until the wait reaches its limit, or null while it does not grow towards one. */
    val dueInMs: Long? get() = if (counting && !due) limit(reading) - waitedMs else null

    fun after(next: OfferReading, nowMs: Long): OfferWait {
        val over = !next.sessionOpen || !next.level.torForAll || next.connected
        val waited = when {
            over -> 0
            counting -> waitedMs + (nowMs - atMs)
            else -> waitedMs
        }
        // Reached while Tor was not connected, at the limit of then or of now
        val reached = (counting && waited >= limit(reading)) || (next.tor != TorState.Connected && waited >= limit(next))
        return OfferWait(
            reading = next,
            atMs = nowMs,
            waitedMs = waited,
            due = !over && (due || reached),
            keptWaiting = keptWaiting && !next.connected,
            keeps = keeps,
            // Tor says it once and goes on trying: held until Tor names another reason or gets through
            torClockWrong = when (val tor = next.tor) {
                is TorState.Failed -> tor.reason == TorFailure.CLOCK_SKEWED
                TorState.Connected, TorState.Off -> false
                is TorState.Connecting -> torClockWrong
            },
        )
    }

    private fun limit(reading: OfferReading) = if (reading.roundFailed) AppConstants.Mediator.ONION_OFFER_ROUND_FAILED_MS else AppConstants.Mediator.ONION_OFFER_MS
}

private sealed interface OfferInput {
    data class Read(val reading: OfferReading) : OfferInput

    data object KeepWaiting : OfferInput
}

/**
 * The offer of Standard while all chats go through Tor and Tor has not connected for a few minutes
 * ([OfferWait]): with the app in front, unlocked, the phone online and the clock not known to be
 * wrong. Null otherwise. It only offers; [SwitchToStandardUseCase] is what a tap runs.
 *
 * One state for the whole app, kept by the application scope from the first screen that asks.
 */
@Singleton
class ObserveStandardOfferUseCase internal constructor(
    routes: MediatorRouteRepository,
    connection: WebSocketRepository,
    tor: TorRepository,
    sessionOpen: Flow<Boolean>,
    network: Flow<NetworkStatus>,
    visibility: AppVisibility,
    clockFault: Flow<Boolean>,
    private val devices: dagger.Lazy<LinkedDevices>,
    scope: CoroutineScope,
    clock: () -> Long,
) {
    @Inject
    constructor(
        routes: MediatorRouteRepository,
        connection: WebSocketRepository,
        torRepository: TorRepository,
        authStateManager: AuthenticationStateManager,
        networkConnectivityRepository: NetworkConnectivityRepository,
        visibility: AppVisibility,
        devices: dagger.Lazy<LinkedDevices>,
        @ApplicationScope scope: CoroutineScope,
    ) : this(
        routes,
        connection,
        torRepository,
        combine(authStateManager.isAuthenticated, authStateManager.isLocked) { open, locked -> open && !locked },
        networkConnectivityRepository.networkStatus,
        visibility,
        connection.clockFault,
        devices,
        scope,
        // Monotonic, and like the delays it does not run while the device sleeps (Doze included)
        clock = { System.nanoTime() / NANOS_PER_MS },
    )

    private val keeps = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    private val readings: Flow<OfferReading> = combine(
        combine(sessionOpen, routes.privacyLevel, connection.isConnected, connection.isDialling) { open, level, connected, dialling ->
            OfferReading(sessionOpen = open, level = level, connected = connected, dialling = dialling)
        },
        combine(network.map { it != NetworkStatus.NO_CONNECTION }, visibility.foreground(), ::Pair),
        tor.route,
        tor.state,
        clockFault,
    ) { socket, (online, foreground), route, state, fault ->
        // Behind a sign-in portal the app has a network and Tor has no way out, which its route says
        socket.copy(online = online && !route.offline, foreground = foreground, roundFailed = route.unreachable, tor = state, clockFault = fault)
    }.distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val offer: StateFlow<StandardOffer?> = merge(readings.map(OfferInput::Read), keeps.map { OfferInput.KeepWaiting })
        .scan(OfferWait(atMs = clock())) { wait, input ->
            when (input) {
                is OfferInput.Read -> wait.after(input.reading, clock())
                OfferInput.KeepWaiting -> wait.keepWaiting()
            }
        }
        .transformLatest { wait ->
            emit(wait.offeredAt)
            val dueInMs = wait.dueInMs ?: return@transformLatest
            delay(dueInMs)
            emit(wait.after(wait.reading, wait.atMs + dueInMs).offeredAt)
        }
        .distinctUntilChanged()
        .map { level -> level?.let { StandardOffer(it, linked = !isMain()) } }
        .stateIn(scope, SharingStarted.Lazily, null)

    operator fun invoke(): StateFlow<StandardOffer?> = offer

    /** The person chose to wait: nothing is offered again until the socket has authenticated once, and after the second time never. */
    fun keepWaiting() {
        keeps.tryEmit(Unit)
    }

    /** A device whose place in the account cannot be read gets no switch. */
    private suspend fun isMain(): Boolean = try {
        devices.get().isMain()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "The device's place in the account was not read (${e.javaClass.simpleName})")
        false
    }

    private companion object {
        const val TAG = "StandardOffer"
        const val NANOS_PER_MS = 1_000_000L
    }
}
