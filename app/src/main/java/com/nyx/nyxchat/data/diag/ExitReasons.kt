package com.nyx.nyxchat.data.diag

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagField
import uniffi.navia_core.DiagKey
import java.io.File
import java.io.IOException

/**
 * What the system says about how earlier runs of the app ended: a native crash, an ANR, a kill for
 * memory. Android 11 and later keep the reason; the log gets the reason and nothing the system
 * attaches to it (no trace, no description). [mark] remembers where the last read ended, floored to the next
 * 10 minutes like every other time in the log, so a run is not read twice.
 */
class ExitReasons(private val context: Context, private val mark: File) {

    fun unseen(): List<CrashRecord> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        val manager = context.getSystemService(ActivityManager::class.java) ?: return emptyList()
        val from = try {
            mark.readText().toLong()
        } catch (e: IOException) {
            0L
        } catch (e: NumberFormatException) {
            0L
        }
        val exits = manager.getHistoricalProcessExitReasons(context.packageName, 0, MAX_READ).filter { it.timestamp >= from }
        if (exits.isEmpty()) return emptyList()
        try {
            mark.parentFile?.mkdirs()
            mark.writeText((exits.maxOf { it.timestamp } / WINDOW_MS * WINDOW_MS + WINDOW_MS).toString())
        } catch (e: IOException) {
            // The next start reads the same exits again; the log may hold a line twice
        }
        return exits.mapNotNull { exit ->
            val code = when (exit.reason) {
                ApplicationExitInfo.REASON_CRASH_NATIVE -> DiagCode.CRASH_NATIVE
                ApplicationExitInfo.REASON_ANR -> DiagCode.CRASH_ANR
                ApplicationExitInfo.REASON_LOW_MEMORY -> DiagCode.CRASH_OOM
                else -> return@mapNotNull null
            }
            val fields = if (code == DiagCode.CRASH_NATIVE) listOf(DiagField(DiagKey.KIND, exit.status.coerceIn(0, MAX_SIGNAL).toUShort())) else emptyList()
            CrashRecord(code, fields, emptyList(), exit.timestamp / CrashSlot.MS_PER_S)
        }
    }

    private companion object {
        const val MAX_READ = 16
        const val MAX_SIGNAL = 31
        const val WINDOW_MS = 600_000L
    }
}
