package com.nyx.nyxchat.domain.tor

import com.nyx.nyxchat.domain.push.repository.PushRegistrationRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import com.nyx.nyxchat.domain.tor.usecase.ChooseInitialPrivacyLevelUseCase
import com.nyx.nyxchat.domain.wake.FakeStayConnectedRepository
import com.nyx.nyxchat.domain.wake.usecase.SetStayConnectedUseCase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import org.mockito.kotlin.mock

/**
 * [MediatorRouteRepository] in memory: the level is whatever was set, and every [setPrivacyLevel] is
 * recorded. With [lowerFails] a lowering is refused, as an unwritten one is by the real store; with
 * [raiseUnstored] a raise takes effect and says it was not stored, as a raise whose write failed does.
 * Built with [chosen] false it is an account that picked no level, which reads as Maximum; with
 * [firstChoiceFails] the first choice is refused.
 */
internal class FakeMediatorRouteRepository(chosen: Boolean = true) : MediatorRouteRepository {
    private val level = MutableStateFlow(if (chosen) PrivacyLevel.STANDARD else PrivacyLevel.MAXIMUM)
    override var isLevelChosen = chosen
    var firstChoiceFails = false
    override val privacyLevel: StateFlow<PrivacyLevel> get() = level
    override val torForAll: Flow<Boolean> get() = level.map { it.torForAll }
    override var isAvailable = true
    var lowerFails = false
    var raiseUnstored = false
    private var unwritten = false
    override var isLevelGuessed = false
    override val raisePending = MutableStateFlow(false)
    val raiseUnderWay: Boolean get() = raisePending.value
    val calls = mutableListOf<PrivacyLevel>()

    /** How many follow the level: a use case that does has taken it in. */
    val levelFollowers: Int get() = level.subscriptionCount.value

    /** What the offer of Standard left behind, and how often it was read. */
    var remembered: PrivacyLevel? = null
    var returnReads = 0

    override fun returnLevel(): PrivacyLevel? {
        returnReads++
        return remembered.takeIf { level.value == PrivacyLevel.STANDARD }
    }

    private var wayBack: PrivacyLevel? = null

    override suspend fun <T> keepingWayBack(level: PrivacyLevel, change: suspend () -> T): T {
        wayBack = level
        return try {
            change()
        } finally {
            wayBack = null
        }
    }

    override fun setRaisePending(pending: Boolean) {
        raisePending.value = pending
    }

    fun startAt(start: PrivacyLevel) {
        level.value = start
    }

    override fun chooseInitialLevel(level: PrivacyLevel): Boolean {
        if (firstChoiceFails) return false
        isLevelChosen = true
        remembered = null
        this.level.value = level
        return true
    }

    override suspend fun setPrivacyLevel(level: PrivacyLevel): Boolean {
        calls += level
        val raising = level > this.level.value
        if (!raising && lowerFails) return false
        // As the store does: the way back changes with the level, in one step
        if (level != this.level.value) remembered = wayBack.takeIf { level == PrivacyLevel.STANDARD && it == this.level.value }
        this.level.value = level
        if (raising) unwritten = raiseUnstored
        return !(raising && raiseUnstored)
    }

    override fun storeRaise(): Boolean {
        if (!raiseUnstored) unwritten = false
        return !unwritten
    }
}

/** The first-choice use case of an account that has chosen already, for a test that only needs setup to complete. */
internal fun chosenLevel() = ChooseInitialPrivacyLevelUseCase(
    FakeMediatorRouteRepository(),
    mock<PushRegistrationRepository>(),
    SetStayConnectedUseCase(FakeStayConnectedRepository()),
)
