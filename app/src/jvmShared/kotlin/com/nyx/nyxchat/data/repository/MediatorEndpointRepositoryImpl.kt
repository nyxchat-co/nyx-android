package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.domain.repository.MediatorEndpointRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Serves the mediator origin ([MediatorOriginConfig], derived from `BASE_URL_WEBSOCKET`) as the
 * service endpoint of the DIDs minted for the mediator, so no host is written into code.
 */
@Singleton
class MediatorEndpointRepositoryImpl @Inject constructor(
    private val mediatorOrigin: MediatorOriginConfig,
) : MediatorEndpointRepository {
    override fun getServiceEndpoint(): String? = mediatorOrigin.origin
}
