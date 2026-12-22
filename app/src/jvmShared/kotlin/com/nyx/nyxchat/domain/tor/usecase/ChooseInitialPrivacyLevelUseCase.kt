package com.nyx.nyxchat.domain.tor.usecase

import com.nyx.nyxchat.domain.push.repository.PushRegistrationRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import com.nyx.nyxchat.domain.wake.usecase.SetStayConnectedUseCase
import com.nyx.nyxchat.utils.logging.Logger
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/**
 * The first choice of a [PrivacyLevel], which onboarding asks for before anything goes to the
 * network. Until then the account reads as [PrivacyLevel.MAXIMUM], with no push transport and no
 * wake stream, so the choice runs what [SetPrivacyLevelUseCase] runs when a level is reached: the
 * push transport, and staying connected at Maximum.
 */
class ChooseInitialPrivacyLevelUseCase @Inject constructor(
    private val routes: MediatorRouteRepository,
    private val pushRegistration: PushRegistrationRepository,
    private val setStayConnected: SetStayConnectedUseCase,
) {
    /** Whether the build offers the levels above standard. */
    val offersTor: Boolean get() = routes.isAvailable

    /** @return whether the choice is stored; nothing changes when it is not */
    suspend operator fun invoke(level: PrivacyLevel): Boolean {
        if (!routes.chooseInitialLevel(level)) return false
        // The choice stands if these cannot be moved now: the registrar and the boot receiver read the level again
        try {
            pushRegistration.selectTransport()
            if (level.maxAnonymity) setStayConnected(true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "The first level was not carried along (${e.javaClass.simpleName})")
        }
        return true
    }

    /**
     * Setup is about to complete with no choice made, which only a restore of an archive with no level
     * can do: the account takes Maximum.
     */
    suspend fun ensureChosen(): Boolean = routes.isLevelChosen || invoke(PrivacyLevel.MAXIMUM)

    private companion object {
        const val TAG = "ChooseInitialPrivacyLevel"
    }
}
