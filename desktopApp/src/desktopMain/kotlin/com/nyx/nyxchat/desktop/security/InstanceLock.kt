package com.nyx.nyxchat.desktop.security

import java.io.File
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.StandardOpenOption

/** The OS file lock that lets one process at a time own the data directory: two would corrupt the vault and Arti's state. */
class InstanceLock private constructor(
    private val channel: FileChannel,
    private val lock: FileLock,
) : AutoCloseable {
    override fun close() {
        lock.release()
        channel.close()
    }

    companion object {
        internal const val FILE_NAME = "instance.lock"
        private const val POLL_MILLIS = 100L

        /** The lock on [dirs], or null when another process still holds it after [waitMillis]: a relaunch waits for the process it replaces. */
        fun acquire(dirs: DesktopAppDirs, waitMillis: Long = 0): InstanceLock? {
            val deadline = System.nanoTime() + waitMillis * 1_000_000
            while (true) {
                tryAcquire(dirs)?.let { return it }
                if (System.nanoTime() >= deadline) return null
                Thread.sleep(POLL_MILLIS)
            }
        }

        private fun tryAcquire(dirs: DesktopAppDirs): InstanceLock? {
            val channel = FileChannel.open(File(dirs.root, FILE_NAME).toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
            val lock = try {
                channel.tryLock()
            } catch (e: OverlappingFileLockException) {
                null
            }
            if (lock == null) {
                channel.close()
                return null
            }
            return InstanceLock(channel, lock)
        }
    }
}
