package com.nyx.nyxchat.domain.devices

import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where a root is made. Only the main device holds a root key, so a use case that mints one asks here first:
 * on the main device it goes on, on a linked device, or on a platform that never holds a root key, it asks the main device ([ask], protocol 7.7) and mints nothing.
 */
@Singleton
class RootAccess @Inject constructor(
    private val devices: LinkedDevices,
    private val requests: dagger.Lazy<RootRequests>,
    private val capabilities: PlatformCapabilities,
) {

    suspend fun isMain(): Boolean = capabilities.canMintRoots && devices.isMain()

    suspend fun ask(op: String, args: JSONObject = JSONObject()): RootRequests.Reply = requests.get().ask(op, args)

    /** [RootRequests.refusedHere]. */
    fun refusedHere(op: String): Boolean = requests.get().refusedHere(op)

    /** [RootRequests.askOnce]. */
    suspend fun askOnce(op: String, args: JSONObject): RootRequests.Reply = requests.get().askOnce(op, args)
}
