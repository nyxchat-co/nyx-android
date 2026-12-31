package com.nyx.nyxchat.data.tor

import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** [MediatorRouteRepository] over [MediatorRouteStore], moved by [MediatorRouteController]. */
@Singleton
class MediatorRouteRepositoryImpl @Inject constructor(
    private val store: MediatorRouteStore,
    private val controller: MediatorRouteController,
) : MediatorRouteRepository {

    override val privacyLevel: StateFlow<PrivacyLevel> get() = store.level

    override val torForAll: Flow<Boolean> get() = store.torForAll

    override val isAvailable: Boolean get() = controller.isAvailable

    override val isLevelChosen: Boolean get() = store.isLevelChosen

    override val isLevelGuessed: Boolean get() = store.isLevelGuessed

    override fun storeRaise(): Boolean = store.storeRaise()

    override fun chooseInitialLevel(level: PrivacyLevel): Boolean = store.chooseInitialLevel(level)

    override val raisePending: StateFlow<Boolean> get() = store.raisePending

    override fun setRaisePending(pending: Boolean) {
        store.isRaisePending = pending
    }

    override fun returnLevel(): PrivacyLevel? = store.returnLevel()

    override suspend fun <T> keepingWayBack(level: PrivacyLevel, change: suspend () -> T): T = store.keepingWayBack(level, change)

    override suspend fun setPrivacyLevel(level: PrivacyLevel): Boolean {
        val from = store.level.value
        return when {
            from == level -> true
            !from.torForAll -> controller.turnOn(level)
            !level.torForAll -> controller.turnOff()
            else -> controller.changeTorLevel(level)
        }
    }
}
