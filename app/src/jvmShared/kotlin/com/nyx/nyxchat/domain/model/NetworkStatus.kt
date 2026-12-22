package com.nyx.nyxchat.domain.model

/**
 * Represents different network connectivity states
 */
enum class NetworkStatus {
    /**
     * Both network interfaces and internet reachability are available
     */
    CONNECTED,

    /**
     * Network interface available (LTE/WiFi) but poor or no internet reachability
     */
    POOR_CONNECTION,

    /**
     * No network interfaces available (no LTE, no WiFi)
     */
    NO_CONNECTION,
}
