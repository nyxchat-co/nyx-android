package com.nyx.nyxchat.domain.repository

import com.nyx.nyxchat.domain.model.NetworkStatus
import kotlinx.coroutines.flow.StateFlow

/**
 * Repository interface for network connectivity monitoring
 * Following clean architecture principles
 */
interface NetworkConnectivityRepository {
    /**
     * Detailed network connectivity state
     * Distinguishes between no interface, poor connection, and full connectivity
     */
    val networkStatus: StateFlow<NetworkStatus>

    /**
     * Backward compatibility - simple boolean for existing code
     * Returns true only when fully connected
     */
    val isConnected: StateFlow<Boolean>
}
