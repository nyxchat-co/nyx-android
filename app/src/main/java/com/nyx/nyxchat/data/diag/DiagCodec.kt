package com.nyx.nyxchat.data.diag

import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagException
import uniffi.navia_core.DiagField
import uniffi.navia_core.DiagMeta
import uniffi.navia_core.diagCrashLine
import uniffi.navia_core.diagInstallPanicHook
import uniffi.navia_core.diagLine
import uniffi.navia_core.diagSeal
import uniffi.navia_core.diagTakePanics
import javax.inject.Inject
import javax.inject.Singleton

/** A sealed report: the age file that goes out and the code the person quotes. */
class SealedReport(val id: String, val displayId: String, val ciphertext: ByteArray, val events: Int, val dropped: Int)

/**
 * Navia's diag calls, behind an interface so the tests need no native library. A call that navia refuses
 * returns null, and the caller counts the event as dropped.
 */
interface DiagCodec {
    fun line(code: DiagCode, fields: List<DiagField>, n: Int, epochSeconds: Long, sincePreviousMs: Long, run: Int): String?

    fun crashLine(code: DiagCode, frames: List<String>, n: Int, epochSeconds: Long, run: Int, fields: List<DiagField> = emptyList()): String?

    fun seal(platform: Int, build: Int, os: Int, level: Int, lines: List<String>): SealedReport

    fun installPanicHook()

    fun takePanics(): List<String>
}

@Singleton
class UniffiDiagCodec @Inject constructor() : DiagCodec {
    override fun line(code: DiagCode, fields: List<DiagField>, n: Int, epochSeconds: Long, sincePreviousMs: Long, run: Int): String? = try {
        diagLine(code, fields, n.toUInt(), epochSeconds.toULong(), sincePreviousMs.toULong(), run.toUInt())
    } catch (e: DiagException) {
        null
    }

    override fun crashLine(code: DiagCode, frames: List<String>, n: Int, epochSeconds: Long, run: Int, fields: List<DiagField>): String? = try {
        diagCrashLine(code, fields, frames, n.toUInt(), epochSeconds.toULong(), 0UL, run.toUInt())
    } catch (e: DiagException) {
        null
    }

    override fun seal(platform: Int, build: Int, os: Int, level: Int, lines: List<String>): SealedReport {
        val sealed = diagSeal(DiagMeta(platform.toUByte(), build.toUInt(), os.toUShort(), level.toUByte(), 0u), lines)
        return SealedReport(sealed.id, sealed.displayId, sealed.ciphertext, sealed.events.toInt(), sealed.dropped.toInt())
    }

    override fun installPanicHook() = diagInstallPanicHook()

    override fun takePanics(): List<String> = diagTakePanics()
}
