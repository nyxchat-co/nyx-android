package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import kotlinx.coroutines.flow.emptyFlow
import org.mockito.kotlin.mock

/** The maximum anonymity mode, chosen and [on] or not. */
fun maximumMode(on: () -> Boolean = { false }) = object : MaxAnonymityMode {
    override fun isOn() = on()

    override val isLevelChosen = true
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
