package com.nyx.nyxchat.data.tor

import com.nyx.navia.pt.naviapt.Naviapt
import com.nyx.nyxchat.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/**
 * [BridgeTransports] on `com.nyx:navia-pt`, our own gomobile build of the Snowflake and webtunnel
 * clients (Snowflake v2.15.4, webtunnel v0.0.7; no Lyrebird, no IPtProxy). Nothing is logged by
 * the library unless a sink is set, and none is.
 *
 * The first call loads `libgojni.so`, so an app that never uses a bridge does not map it. The
 * calls block while a transport listens or closes, so they run on the I/O dispatcher.
 */
@Singleton
class NaviaPtBridgeTransports @Inject constructor(
    @IoDispatcher private val io: CoroutineDispatcher,
) : BridgeTransports {

    override suspend fun start(transport: String): Int = withContext(io) {
        val port = try {
            when (transport) {
                TorBridgePlan.SNOWFLAKE -> Naviapt.startSnowflake(null)
                TorBridgePlan.WEBTUNNEL -> Naviapt.startWebtunnel()
                else -> throw BridgeTransportException(CODE_UNSUPPORTED)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: BridgeTransportException) {
            throw e
        } catch (e: Exception) {
            throw BridgeTransportException(Naviapt.lastError(transport).ifEmpty { CODE_START_FAILED })
        } catch (e: LinkageError) {
            throw BridgeTransportException(CODE_LIBRARY)
        }
        if (port !in PORTS) throw BridgeTransportException(CODE_START_FAILED)
        port.toInt()
    }

    override suspend fun stopAll() = withContext(io) {
        try {
            Naviapt.stopAll()
        } catch (e: LinkageError) {
            // Never loaded, so nothing runs
        }
    }

    internal companion object {
        const val CODE_UNSUPPORTED = "unsupported_transport"
        const val CODE_START_FAILED = "pt_start_failed"
        const val CODE_LIBRARY = "library_unavailable"
        private val PORTS = 1L..65535L
    }
}
