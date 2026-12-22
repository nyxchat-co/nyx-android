package com.nyx.nyxchat.data.tor

import uniffi.navia_tor.StatusListener
import uniffi.navia_tor.TorConfig
import uniffi.navia_tor.TorException
import uniffi.navia_tor.TorManager
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import uniffi.navia_tor.PtEndpoint as NativePtEndpoint
import uniffi.navia_tor.TorStatus as NativeStatus
import uniffi.navia_tor.builtinSnowflakeBridgeLines as nativeBuiltinSnowflakeBridgeLines

/**
 * [TorEngine] on navia-tor (`libnavia_tor.so`, Arti), the second native library of the Navia AAR.
 * UniFFI types stay in this file.
 *
 * Building this object loads nothing: the library is loaded by the first call that needs the
 * manager, so an app that never opens a whistle never maps Arti into its process.
 *
 * Every failure of the library leaves as a [TorEngineException] with its fixed code. The text of
 * a native error is never copied: Arti's own messages can name onion hosts, bridge addresses or
 * relays.
 */
@Singleton
class UniffiTorEngine @Inject constructor() : TorEngine {

    private val manager: TorManager by lazy { TorManager() }

    // The native side keeps a callback pointer, so the Kotlin object has to stay reachable
    @Volatile
    private var nativeListener: StatusListener? = null

    override suspend fun start(config: TorStartConfig) = guarded {
        manager.start(
            TorConfig(
                config.stateDir,
                config.cacheDir,
                config.onionHosts,
                config.bridgeLines,
                config.ptEndpoints.map { NativePtEndpoint(it.transport, it.port.toUShort()) },
            ),
        )
    }

    override fun setStatusListener(listener: ((TorStatus) -> Unit)?) = guarded {
        if (listener == null && nativeListener == null) return@guarded
        val native = listener?.let { forward ->
            object : StatusListener {
                override fun onStatus(status: NativeStatus) = forward(status.toStatus())
            }
        }
        nativeListener = native
        manager.setStatusListener(native)
    }

    override suspend fun openPort(isolationKey: String): Int = guarded { manager.openPort(isolationKey).toInt() }

    override fun closePort(isolationKey: String) = guarded { manager.closePort(isolationKey) }

    override fun proxySecret(): String = guarded { manager.proxySecret() }

    override fun setDormant(dormant: Boolean) = guarded { manager.setDormant(dormant) }

    override suspend fun stop() = guarded { manager.stop() }

    override suspend fun wipe() = guarded { manager.wipe() }

    override suspend fun wipePaths(stateDir: String, cacheDir: String) = guarded { manager.wipePaths(stateDir, cacheDir) }

    override fun builtinSnowflakeBridgeLines(): List<String> = guarded { nativeBuiltinSnowflakeBridgeLines() }

    private inline fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: TorException) {
        throw TorEngineException(codeOf(e))
    } catch (e: Exception) {
        throw TorEngineException(CODE_INTERNAL)
    } catch (e: LinkageError) {
        // The library or its bindings did not load: missing .so, or a checksum that does not match
        throw TorEngineException(CODE_LIBRARY)
    }

    internal companion object {
        const val CODE_INTERNAL = "internal"
        const val CODE_LIBRARY = "library_unavailable"

        /** `ClientInit` is `client_init`: the code of the Rust error, which no variant carries as data. */
        fun codeOf(e: TorException): String = e.javaClass.simpleName.replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").lowercase().ifEmpty { CODE_INTERNAL }

        fun NativeStatus.toStatus(): TorStatus = when (this) {
            is NativeStatus.Off -> TorStatus.Off
            is NativeStatus.Bootstrapping -> TorStatus.Bootstrapping(pct.toInt().coerceIn(0, MAX_PERCENT))
            is NativeStatus.Ready -> TorStatus.Ready
            is NativeStatus.Stalled -> TorStatus.Failed(reason)
        }

        private const val MAX_PERCENT = 100
    }
}
