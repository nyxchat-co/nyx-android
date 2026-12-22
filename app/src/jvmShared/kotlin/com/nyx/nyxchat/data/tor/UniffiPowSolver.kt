package com.nyx.nyxchat.data.tor

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import uniffi.navia_tor.PowCancel
import uniffi.navia_tor.TorException
import uniffi.navia_tor.powSolve
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [PowSolver] on navia-tor's `pow_solve` (the same native library as [UniffiTorEngine]). UniFFI
 * types stay in this file. The search runs on the library's own threads, so the caller's
 * dispatcher stays free; cancelling the caller cancels the native search through its [PowCancel]
 * token, and the token is destroyed on every way out.
 *
 * A failure leaves as a [TorEngineException] with its fixed code, as in [UniffiTorEngine]; no
 * native text is copied.
 */
@Singleton
class UniffiPowSolver @Inject constructor() : PowSolver {

    override suspend fun solve(nonce: ByteArray, did: String, bits: Int): Long {
        if (bits < 0) throw TorEngineException(CODE_INVALID_ARGUMENT)
        val cancel = PowCancel()
        try {
            return powSolve(nonce, did, bits.toUInt(), cancel).toLong()
        } catch (e: CancellationException) {
            // The native search sees the token even when the future that waits for it is dropped
            cancel.cancel()
            throw e
        } catch (e: TorException) {
            throw TorEngineException(UniffiTorEngine.codeOf(e))
        } catch (e: Exception) {
            throw TorEngineException(UniffiTorEngine.CODE_INTERNAL)
        } catch (e: LinkageError) {
            throw TorEngineException(UniffiTorEngine.CODE_LIBRARY)
        } finally {
            withContext(NonCancellable) { cancel.destroy() }
        }
    }

    private companion object {
        const val CODE_INVALID_ARGUMENT = "invalid_pow_argument"
    }
}
