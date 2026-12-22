package com.nyx.nyxchat.data.network

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.constants.AppConstants
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Network configuration shared by the OkHttp client and the certificate-pinning setup.
 *
 * There is no REST base URL here: the app talks to the mediator over the WebSocket in
 * `BuildConfig.BASE_URL_WEBSOCKET`, so the only thing left to centralise is the timeout and
 * pinning policy.
 */
@Singleton
class NetworkConfig
@Inject
constructor() {
    companion object {
        // Connection timeouts
        const val CONNECT_TIMEOUT_SECONDS = AppConstants.Network.CONNECT_TIMEOUT_SECONDS
        const val READ_TIMEOUT_SECONDS = AppConstants.Network.READ_TIMEOUT_SECONDS
        const val WRITE_TIMEOUT_SECONDS = AppConstants.Network.WRITE_TIMEOUT_SECONDS
    }

    /**
     * Check if certificate pinning should be enabled
     */
    fun shouldEnableCertificatePinning(): Boolean = !BuildConfig.DEBUG
}
