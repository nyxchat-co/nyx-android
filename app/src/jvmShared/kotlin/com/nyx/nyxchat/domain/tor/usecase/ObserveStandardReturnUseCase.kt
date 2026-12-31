package com.nyx.nyxchat.domain.tor.usecase

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import com.nyx.nyxchat.domain.tor.repository.TorRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * When the chat list shows the way back from Standard: at the first time it can in a process, after
 * the phone moved to another network, and a day after the list last drew it. Offered, it stays until
 * the app leaves the front, a lock or a change of the level. Only a row that was drawn counts as
 * shown.
 *
 * [showing] numbers the offers, so the list can tell a new one from the one it has drawn; null while
 * there is none.
 */
internal data class ReturnRow(
    val showing: Int? = null,
    val offers: Int = 0,
    val eligible: Boolean = false,
    val shownAtMs: Long? = null,
    val networkChanged: Boolean = false,
) {
    /** [isEligible]: the app is in front and unlocked, and there is a level to go back to. */
    fun eligibility(isEligible: Boolean, nowMs: Long): ReturnRow = when {
        !isEligible -> copy(eligible = false, showing = null)
        showing != null || !isDue(nowMs) -> copy(eligible = true)
        else -> offer()
    }

    fun onNetworkChanged(): ReturnRow = if (eligible) offer().copy(networkChanged = true) else copy(networkChanged = true)

    /** The chat list has the row on screen. */
    fun onDrawn(nowMs: Long): ReturnRow = if (showing == null) this else copy(shownAtMs = nowMs, networkChanged = false)

    /** The person is switching right now: it is not said back to them at once. */
    fun onSwitching(nowMs: Long): ReturnRow = copy(showing = null, shownAtMs = nowMs, networkChanged = false)

    /** The tap on the row did not raise the level: it is due, however lately it was drawn. */
    fun onNotGoneBack(): ReturnRow = copy(shownAtMs = null)

    private fun isDue(nowMs: Long): Boolean {
        val last = shownAtMs ?: return true
        // A clock that was set back would otherwise hold it for as long as it was moved
        return networkChanged || nowMs < last || nowMs - last >= AppConstants.Mediator.STANDARD_RETURN_AGAIN_MS
    }

    private fun offer() = copy(showing = offers + 1, offers = offers + 1, eligible = true)
}

/**
 * Whether the chat list offers the way back to the level the person left through the offer of
 * Standard ([ReturnRow]). The stored level is read only with the session open. It only offers;
 * [ReturnFromStandardUseCase] is what a tap runs.
 */
@Singleton
class ObserveStandardReturnUseCase internal constructor(
    private val routes: MediatorRouteRepository,
    tor: TorRepository,
    sessionOpen: Flow<Boolean>,
    visibility: AppVisibility,
    scope: CoroutineScope,
    private val clock: () -> Long,
) {
    @Inject
    constructor(
        routes: MediatorRouteRepository,
        torRepository: TorRepository,
        authStateManager: AuthenticationStateManager,
        visibility: AppVisibility,
        @ApplicationScope scope: CoroutineScope,
    ) : this(
        routes,
        torRepository,
        combine(authStateManager.isAuthenticated, authStateManager.isLocked) { open, locked -> open && !locked },
        visibility,
        scope,
        // Wall time: a day counts the hours the phone slept too
        clock = System::currentTimeMillis,
    )

    private data class Conditions(val sessionOpen: Boolean, val level: PrivacyLevel, val foreground: Boolean)

    @Volatile
    private var conditions: Conditions? = null

    private val row = MutableStateFlow(ReturnRow())

    private val showing: StateFlow<Int?> = row.map { it.showing }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, null)

    // From the start, so the background and a network change are seen before the list is
    init {
        scope.launch {
            combine(sessionOpen, routes.privacyLevel, visibility.foreground(), ::Conditions).distinctUntilChanged().collect {
                conditions = it
                step { row -> row }
            }
        }
        scope.launch { tor.networkChanges.collect { step(ReturnRow::onNetworkChanged) } }
    }

    operator fun invoke(): StateFlow<Int?> = showing

    /** The chat list has drawn the row. */
    fun drawn() {
        val now = clock()
        step { it.onDrawn(now) }
    }

    /** The person is switching to Standard through the offer. Called before the level moves. */
    fun switching() {
        val now = clock()
        step { it.onSwitching(now) }
    }

    /** The way back was tried and the level is not back. */
    fun notGoneBack() = step(ReturnRow::onNotGoneBack)

    private fun step(change: (ReturnRow) -> ReturnRow) {
        row.update { change(it).eligibility(isEligible(), clock()) }
    }

    private fun isEligible(): Boolean = conditions?.let { it.sessionOpen && it.foreground && it.level == PrivacyLevel.STANDARD && routes.returnLevel() != null } == true
}
