package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The day's count of automatic downloads per sender DID (`docs/protocols/attachments.md`, "On the device": at most 50,
 * "The app helps"), kept in [AutoDownloadPreferences], so a process the system kills and starts
 * again lets no more through on the same day. The day is the UTC day by the device clock.
 *
 * No DID is stored. Each is kept as base64url of its HMAC-SHA256 under a random key of the day,
 * truncated to [TAG_BYTES] bytes, and the day's key and counts are replaced, not added to, when the
 * day changes: only today's counts are kept, and nothing links one day's senders to another's.
 */
@Singleton
class AutoDownloadCounts internal constructor(
    private val preferences: AutoDownloadPreferences,
    private val ioDispatcher: CoroutineDispatcher,
    private val clock: () -> Long,
    private val random: SecureRandom,
) {
    @Inject
    constructor(
        preferences: AutoDownloadPreferences,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ) : this(preferences, ioDispatcher, System::currentTimeMillis, SecureRandom())

    private val mutex = Mutex()

    /** Counts one automatic download of [senderDid] today; false, counting nothing, once it reached [cap] today. */
    suspend fun take(senderDid: String, cap: Int): Boolean = mutex.withLock {
        withContext(ioDispatcher) {
            val today = Math.floorDiv(clock(), DAY_MS)
            val day = load()?.takeIf { it.day == today } ?: Day(today, ByteArray(KEY_BYTES).also(random::nextBytes), mutableMapOf())
            val tag = day.tagOf(senderDid)
            val count = day.counts[tag] ?: 0
            if (count >= cap) return@withContext false
            day.counts[tag] = count + 1
            preferences.putString(KEY, day.encode())
            true
        }
    }

    /** The stored day, or null when there is none or it does not read as one. */
    private fun load(): Day? {
        val parts = preferences.getString(KEY)?.split(FIELD) ?: return null
        if (parts.size != 4 || parts[0] != VERSION) return null
        return try {
            val counts = mutableMapOf<String, Int>()
            if (parts[3].isNotEmpty()) {
                for (entry in parts[3].split(ENTRY)) {
                    val (tag, count) = entry.split(COUNT).takeIf { it.size == 2 } ?: return null
                    counts[tag] = count.toInt()
                }
            }
            Day(parts[1].toLong(), BASE64_DECODER.decode(parts[2]), counts).takeIf { it.key.size == KEY_BYTES }
        } catch (e: IllegalArgumentException) {
            // A number or a key that does not read: start the day again
            null
        }
    }

    private class Day(val day: Long, val key: ByteArray, val counts: MutableMap<String, Int>) {
        fun tagOf(senderDid: String): String {
            val mac = Mac.getInstance(MAC_ALGORITHM)
            mac.init(SecretKeySpec(key, MAC_ALGORITHM))
            return BASE64_ENCODER.encodeToString(mac.doFinal(senderDid.toByteArray(Charsets.UTF_8)).copyOf(TAG_BYTES))
        }

        fun encode(): String = listOf(
            VERSION,
            day.toString(),
            BASE64_ENCODER.encodeToString(key),
            counts.entries.joinToString(ENTRY) { (tag, count) -> "$tag$COUNT$count" },
        ).joinToString(FIELD)
    }

    private companion object {
        const val KEY = "auto_download_counts"
        const val VERSION = "1"
        const val FIELD = "|"
        const val ENTRY = ","
        const val COUNT = "="
        const val MAC_ALGORITHM = "HmacSHA256"
        const val KEY_BYTES = 32
        const val TAG_BYTES = 16
        const val DAY_MS = 86_400_000L
        val BASE64_ENCODER: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()
        val BASE64_DECODER: Base64.Decoder = Base64.getUrlDecoder()
    }
}
