package com.nyx.nyxchat.data.tor

/**
 * The Tor client as the controller uses it: navia-tor's `TorManager`, without its types. The one
 * implementation, [UniffiTorEngine], is a thin shell over the native library, so the rest of this
 * package, and its tests, never load it.
 */
interface TorEngine {
    /** Starts the client and returns; bootstrapping goes on in the background. Errors leave nothing started. */
    suspend fun start(config: TorStartConfig)

    /**
     * [listener] on every change of the client's status, and at once with the current one. It may
     * be called from any thread. Null removes it.
     */
    fun setStatusListener(listener: ((TorStatus) -> Unit)?)

    /**
     * The loopback SOCKS5 port of [isolationKey]'s own isolated client; the same key gives the same
     * port until closed. A key is 1 to 256 bytes and a session holds 64 ports (`invalid_isolation_key`,
     * `too_many_ports`).
     */
    suspend fun openPort(isolationKey: String): Int

    fun closePort(isolationKey: String)

    /**
     * The password of every SOCKS5 port of the running session (64 lowercase hex characters); the
     * username is the isolation key the port was opened with. It is new on every start and gone
     * with the session, so it is read at each connection and never kept (`not_started` without a
     * session).
     */
    fun proxySecret(): String

    /** Soft-dormant on background, awake on resume; nothing without a session. */
    fun setDormant(dormant: Boolean)

    /** Ends the session and keeps the state on disk. */
    suspend fun stop()

    /** Ends the session and deletes the directories of the last start. */
    suspend fun wipe()

    /** The same for a process that has not started Tor. */
    suspend fun wipePaths(stateDir: String, cacheDir: String)

    /** The built-in Snowflake lines, for [TorStartConfig.bridgeLines]. */
    fun builtinSnowflakeBridgeLines(): List<String>
}

/** A pluggable transport the app runs, and the loopback port of its SOCKS5 listener. */
data class PtEndpoint(val transport: String, val port: Int)

/**
 * What the client starts with. [toString] gives counts only: the onion hosts and bridge lines are
 * not to be read from a log line.
 */
class TorStartConfig(
    val stateDir: String,
    val cacheDir: String,
    val onionHosts: List<String>,
    val bridgeLines: List<String>,
    val ptEndpoints: List<PtEndpoint>,
) {
    override fun toString(): String = "TorStartConfig(onionHosts=${onionHosts.size}, bridgeLines=${bridgeLines.size}, ptEndpoints=${ptEndpoints.size})"
}

/** The native client refused a call. [code] is its stable code (`client_init`, `too_many_ports`, ...) and the whole message. */
class TorEngineException(val code: String) : Exception(code)
