package com.nyx.nyxchat.desktop.storage

import com.nyx.nyxchat.data.crypto.fsyncDirectory
import com.nyx.nyxchat.data.local.preferences.KeyValueEditor
import com.nyx.nyxchat.data.local.preferences.KeyValueStore
import com.nyx.nyxchat.utils.logging.Logger
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Where an [EncryptedFileKeyValueStore] gets the key its file is sealed under. */
interface SealKeys {
    /** Whether a file made now is sealed under the key of the OS secret store; the answer is recorded in that file. */
    fun newFilesDeviceBound(): Boolean

    /**
     * A fresh 32-byte key for a file of the recorded mode. A device-bound key is generated only with [create], for a file that does not
     * exist yet.
     *
     * @throws KeyStoreUnavailableException when a device-bound key cannot be had
     */
    fun key(deviceBound: Boolean, create: Boolean): ByteArray
}

/** The OS secret store did not give the key of a file that was sealed under it. The file is left as it is. */
class KeyStoreUnavailableException(cause: Throwable? = null) : GeneralSecurityException("The OS secret store is unavailable", cause)

/**
 * A [KeyValueStore] kept in one file that AES-256-GCM seals under a key from [keys]. The file starts
 * with a byte that records whether that key came from the OS secret store, and the key is chosen
 * from that byte, never from what the store answers today: a file made without a store stays so, and
 * a device-bound file whose store is gone fails with [KeyStoreUnavailableException] instead of being
 * rewritten under another key. The key is derived once per store.
 *
 * The file is read when the store is first used and held in memory after that; every change writes
 * the whole file again through a temporary one, so a reader finds the old file or the new one.
 * [apply] writes on a thread of the store's own, and what it has not written yet is written when the process ends; [commit] writes
 * before it returns.
 *
 * A file that does not open (the key is gone, or the file was changed) fails every read with a
 * [GeneralSecurityException], as an unreadable `EncryptedSharedPreferences` does on Android. The
 * stores built on this one treat a read that fails as the safe answer, and nothing here replaces
 * the file with an empty one.
 *
 * [close] writes what [apply] had queued, for a few seconds at most, then drops the key and the cached
 * entries and ends all writing, so that nothing rewrites the file after a wipe.
 */
class EncryptedFileKeyValueStore(
    private val file: File,
    private val keys: SealKeys,
) : KeyValueStore, AutoCloseable {
    private val lock = Any()
    private val writeLock = Any()
    private val writer = Executors.newSingleThreadExecutor { task -> Thread(task, "prefs-${file.name}").apply { isDaemon = true } }
    private var entries: Map<String, Any>? = null
    private var deviceBound: Boolean? = null
    private var sealKey: ByteArray? = null
    private var dirty = false
    private var closed = false
    private val flushOnExit = Thread(::flush)

    init {
        Runtime.getRuntime().addShutdownHook(flushOnExit)
    }

    override fun getString(key: String, defaultValue: String?): String? = (read()[key] as String?) ?: defaultValue

    override fun getBoolean(key: String, defaultValue: Boolean): Boolean = read()[key] as Boolean? ?: defaultValue

    override fun getInt(key: String, defaultValue: Int): Int = read()[key] as Int? ?: defaultValue

    override fun getLong(key: String, defaultValue: Long): Long = read()[key] as Long? ?: defaultValue

    override fun contains(key: String): Boolean = read().containsKey(key)

    override val all: Map<String, Any?> get() = read()

    override fun edit(): KeyValueEditor = Editor()

    override fun close() {
        writer.shutdown()
        if (!writer.awaitTermination(FLUSH_WAIT_SECONDS, TimeUnit.SECONDS)) writer.shutdownNow()
        synchronized(lock) {
            closed = true
            entries = null
        }
        synchronized(writeLock) {}
        synchronized(lock) {
            sealKey?.fill(0)
            sealKey = null
        }
        runCatching { Runtime.getRuntime().removeShutdownHook(flushOnExit) }
    }

    /** Returns once every [KeyValueEditor.apply] made before has been written. */
    internal fun awaitWrites() {
        writer.submit {}.get()
    }

    private fun read(): Map<String, Any> = synchronized(lock) {
        if (closed) return emptyMap()
        entries ?: load().also { entries = it }
    }

    private fun load(): Map<String, Any> {
        if (!file.exists()) return emptyMap()
        val sealed = file.readBytes()
        if (sealed.size < HEADER_BYTES + NONCE_BYTES + TAG_BYTES) throw GeneralSecurityException("The preferences file is too short")
        val mode = when (sealed[0].toInt()) {
            MODE_NO_STORE -> false
            MODE_DEVICE -> true
            else -> throw GeneralSecurityException("The preferences file has an unknown key mode")
        }
        deviceBound = mode
        val key = sealKey(mode, create = false)
        val plain = cipher(Cipher.DECRYPT_MODE, key, sealed.copyOfRange(HEADER_BYTES, HEADER_BYTES + NONCE_BYTES), mode)
            .doFinal(sealed, HEADER_BYTES + NONCE_BYTES, sealed.size - HEADER_BYTES - NONCE_BYTES)
        return try {
            decode(plain)
        } finally {
            plain.fill(0)
        }
    }

    private fun sealKey(deviceBound: Boolean, create: Boolean): ByteArray = synchronized(lock) {
        if (closed) throw IOException("The preferences store is closed")
        sealKey ?: keys.key(deviceBound, create).also { sealKey = it }
    }

    private fun write(entries: Map<String, Any>) {
        val plain = encode(entries)
        val nonce = ByteArray(NONCE_BYTES).also(SecureRandom()::nextBytes)
        val sealed = try {
            val mode = synchronized(lock) { deviceBound ?: keys.newFilesDeviceBound().also { deviceBound = it } }
            val key = sealKey(mode, create = !file.exists())
            byteArrayOf((if (mode) MODE_DEVICE else MODE_NO_STORE).toByte()) + nonce + cipher(Cipher.ENCRYPT_MODE, key, nonce, mode).doFinal(plain)
        } finally {
            plain.fill(0)
        }
        val directory = file.absoluteFile.parentFile
        val temporary = File(directory, file.name + TEMPORARY_SUFFIX)
        FileOutputStream(temporary).use { out ->
            out.write(sealed)
            out.fd.sync()
        }
        if (synchronized(lock) { closed }) {
            temporary.delete()
            throw IOException("The preferences store is closed")
        }
        Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        fsyncDirectory(directory)
    }

    private fun cipher(operation: Int, key: ByteArray, nonce: ByteArray, deviceBound: Boolean): Cipher = Cipher.getInstance(TRANSFORMATION).apply {
        init(operation, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BYTES * 8, nonce))
        updateAAD(file.name.toByteArray(Charsets.UTF_8))
        updateAAD(byteArrayOf((if (deviceBound) MODE_DEVICE else MODE_NO_STORE).toByte()))
    }

    private fun encode(entries: Map<String, Any>): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeByte(FORMAT)
            out.writeInt(entries.size)
            entries.forEach { (key, value) ->
                out.writeUTF(key)
                when (value) {
                    is String -> {
                        out.writeByte(STRING)
                        val bytes = value.toByteArray(Charsets.UTF_8)
                        out.writeInt(bytes.size)
                        out.write(bytes)
                    }
                    is Boolean -> {
                        out.writeByte(BOOLEAN)
                        out.writeBoolean(value)
                    }
                    is Int -> {
                        out.writeByte(INT)
                        out.writeInt(value)
                    }
                    is Long -> {
                        out.writeByte(LONG)
                        out.writeLong(value)
                    }
                    else -> throw IllegalArgumentException("Unsupported preference type")
                }
            }
        }
        return bytes.toByteArray()
    }

    private fun decode(plain: ByteArray): Map<String, Any> = DataInputStream(ByteArrayInputStream(plain)).use { input ->
        if (input.readUnsignedByte() != FORMAT) throw GeneralSecurityException("The preferences file has an unknown format")
        buildMap {
            repeat(input.readInt()) {
                val key = input.readUTF()
                put(
                    key,
                    when (input.readUnsignedByte()) {
                        STRING -> String(input.readNBytes(input.readInt()), Charsets.UTF_8)
                        BOOLEAN -> input.readBoolean()
                        INT -> input.readInt()
                        LONG -> input.readLong()
                        else -> throw GeneralSecurityException("The preferences file holds an unknown type")
                    },
                )
            }
        }
    }

    private inner class Editor : KeyValueEditor {
        private val changes = mutableListOf<(MutableMap<String, Any>) -> Unit>()

        override fun putString(key: String, value: String?) = also { changes += { if (value == null) it.remove(key) else it[key] = value } }

        override fun putBoolean(key: String, value: Boolean) = also { changes += { it[key] = value } }

        override fun putInt(key: String, value: Int) = also { changes += { it[key] = value } }

        override fun putLong(key: String, value: Long) = also { changes += { it[key] = value } }

        override fun remove(key: String) = also { changes += { it.remove(key) } }

        override fun clear() = also { changes += { it.clear() } }

        override fun apply() {
            synchronized(lock) {
                if (closed) return
                entries = next()
                dirty = true
            }
            try {
                writer.execute(::flush)
            } catch (e: RejectedExecutionException) {
                // The store was closed: nothing is written any more
            }
        }

        override fun commit(): Boolean = synchronized(writeLock) {
            try {
                val next = synchronized(lock) { next() }
                write(next)
                synchronized(lock) {
                    if (closed) return false
                    entries = next
                    dirty = false
                }
                true
            } catch (e: IOException) {
                false
            } catch (e: GeneralSecurityException) {
                false
            }
        }

        private fun next(): Map<String, Any> = read().toMutableMap().also { map -> changes.forEach { it(map) } }
    }

    private fun flush() {
        synchronized(writeLock) {
            val pending = synchronized(lock) {
                if (closed || !dirty) return
                dirty = false
                entries
            } ?: return
            try {
                write(pending)
            } catch (e: IOException) {
                Logger.w(TAG, "A preference was not written (${e.javaClass.simpleName})")
            } catch (e: GeneralSecurityException) {
                Logger.w(TAG, "A preference was not written (${e.javaClass.simpleName})")
            }
        }
    }

    private companion object {
        const val TAG = "EncryptedFileKeyValueStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TEMPORARY_SUFFIX = ".tmp"
        const val FLUSH_WAIT_SECONDS = 5L
        const val HEADER_BYTES = 1
        const val MODE_NO_STORE = 0
        const val MODE_DEVICE = 1
        const val NONCE_BYTES = 12
        const val TAG_BYTES = 16
        const val FORMAT = 1
        const val STRING = 0
        const val BOOLEAN = 1
        const val INT = 2
        const val LONG = 3
    }
}
