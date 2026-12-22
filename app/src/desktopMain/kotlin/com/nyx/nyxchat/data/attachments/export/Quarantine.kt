package com.nyx.nyxchat.data.attachments.export

import com.nyx.nyxchat.utils.logging.Logger
import com.sun.jna.Library
import com.sun.jna.Native
import java.io.File
import java.io.IOException

/**
 * Marks a file written from what a contact sent as coming from outside, so that the system asks before it opens: the
 * `com.apple.quarantine` attribute on macOS, which Gatekeeper reads, and the `Zone.Identifier` stream with `ZoneId=3` on Windows,
 * which SmartScreen and Office read. Linux has no such mark.
 */
internal object Quarantine {
    private interface LibC : Library {
        fun setxattr(path: String, name: String, value: ByteArray, size: Long, position: Int, options: Int): Int
    }

    private const val MAC_ATTRIBUTE = "com.apple.quarantine"
    private const val WINDOWS_STREAM = "Zone.Identifier"
    private const val WINDOWS_ZONE = "[ZoneTransfer]\r\nZoneId=3\r\n"

    /** Marks [file]; a file that cannot be marked is left as it is, and the failure is logged. */
    fun mark(file: File, os: String = System.getProperty("os.name"), nowSeconds: Long = System.currentTimeMillis() / 1000) {
        try {
            when {
                os.startsWith("Mac") -> macMark(file, nowSeconds)
                os.startsWith("Windows") -> File("${file.path}:$WINDOWS_STREAM").writeText(WINDOWS_ZONE)
            }
        } catch (e: IOException) {
            Logger.w(TAG, "The file could not be marked as downloaded: ${e.javaClass.simpleName}")
        }
    }

    private fun macMark(file: File, nowSeconds: Long) {
        val value = "0083;%x;Nyx;".format(nowSeconds).toByteArray(Charsets.US_ASCII)
        if (Native.load("c", LibC::class.java).setxattr(file.path, MAC_ATTRIBUTE, value, value.size.toLong(), 0, 0) != 0) throw IOException("setxattr failed: ${Native.getLastError()}")
    }

    private const val TAG = "Quarantine"
}
