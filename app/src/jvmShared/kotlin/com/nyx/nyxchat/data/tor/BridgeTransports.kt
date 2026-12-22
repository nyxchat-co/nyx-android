package com.nyx.nyxchat.data.tor

/**
 * The pluggable transports that navia-tor's bridges need, running in this process behind a
 * loopback SOCKS5 port each. Snowflake and webtunnel only.
 */
interface BridgeTransports {
    /**
     * Starts [transport] (`snowflake` or `webtunnel`) and returns its port. A transport that
     * already runs returns the port it has.
     *
     * @throws BridgeTransportException when it does not start.
     */
    suspend fun start(transport: String): Int

    /** Closes every transport and the connections through them. A restart gives new ports. */
    suspend fun stopAll()
}

/** A transport did not start. [code] is fixed text (`listen_failed`, `invalid_config`, ...), never a bridge or an address. */
class BridgeTransportException(val code: String) : Exception(code)
