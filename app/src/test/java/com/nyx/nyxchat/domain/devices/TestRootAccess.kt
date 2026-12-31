package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

/** The maximum anonymity mode, chosen and [on] or not. */
fun maximumMode(on: () -> Boolean = { false }) = object : MaxAnonymityMode {
    override fun isOn() = on()

    override val isLevelChosen = true
}

/** The routes at [level], with a raise of it under way or not. */
fun routesAt(level: StateFlow<PrivacyLevel> = MutableStateFlow(PrivacyLevel.STANDARD), raising: StateFlow<Boolean> = MutableStateFlow(false)): MediatorRouteRepository = mock {
    on { privacyLevel } doReturn level
    on { raisePending } doReturn raising
}

/** A [RootAccess] for a use case test: [main] says which role this device has, [mints] whether its platform may hold a root key, and [requests] answers what a linked device asks. */
fun rootAccess(main: Boolean = true, mints: Boolean = true, requests: RootRequests = mock()): RootAccess {
    val devices = object : LinkedDevices {
        override fun observe() = emptyFlow<List<AccountDevice>>()

        override suspend fun isMain() = main
    }
    return RootAccess(
        devices,
        { requests },
        object : PlatformCapabilities {
            override val canMintRoots = mints
        },
    )
}
