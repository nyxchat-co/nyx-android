package com.nyx.nyxchat.data.attachments.decode

import android.os.Build
import android.os.Process
import java.io.File
import java.io.IOException

/**
 * Whether the current process is the isolated one [IsolatedImageDecoderService] runs in
 * (`docs/protocols/attachments.md`, "On the device"). Android starts the app's `Application` there too, in a process with no
 * files, no Keystore and no network, where the app's start-up would throw; `NyxChat.onCreate`
 * asks this first and returns.
 *
 * API 28 and later say it through [Process.isIsolated]. Below that the process is told by its
 * name, which the manifest gives the service as [DECODER_PROCESS_SUFFIX] after the package name;
 * the name is read from `/proc/self/cmdline`, which every process may read, the isolated one
 * included, and which the platform sets before it creates the `Application`.
 */
object IsolatedProcess {

    /** The `android:process` of the decoder service in the manifest (`MergedManifestTest`). */
    const val DECODER_PROCESS_SUFFIX = ":image_decoder"

    private const val CMDLINE_MAX_BYTES = 512

    private val selfCmdline = File("/proc/self/cmdline")

    /** Whether this process is isolated. */
    fun isCurrent(): Boolean = detect(Build.VERSION.SDK_INT, ::platformIsIsolated) { processName(selfCmdline) }

    /**
     * Whether a process on API [sdkInt] is isolated: what [platformIsolated] says on API 28 and
     * later, and below that whether [processName] ends in [DECODER_PROCESS_SUFFIX].
     */
    internal fun detect(sdkInt: Int, platformIsolated: () -> Boolean, processName: () -> String?): Boolean = if (sdkInt >= Build.VERSION_CODES.P) {
        platformIsolated()
    } else {
        processName()?.endsWith(DECODER_PROCESS_SUFFIX) == true
    }

    /** The process name in a `cmdline` file: its bytes up to the first NUL, or null when there is none to read. */
    internal fun processName(cmdline: File): String? = try {
        val bytes = ByteArray(CMDLINE_MAX_BYTES)
        val count = cmdline.inputStream().use { input ->
            var filled = 0
            while (filled < bytes.size) {
                val read = input.read(bytes, filled, bytes.size - filled)
                if (read < 0) break
                filled += read
            }
            filled
        }
        val end = (0 until count).firstOrNull { bytes[it] == 0.toByte() } ?: count
        if (end == 0) null else String(bytes, 0, end, Charsets.UTF_8)
    } catch (e: IOException) {
        null
    } catch (e: SecurityException) {
        null
    }

    private fun platformIsIsolated(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && Process.isIsolated()
}
