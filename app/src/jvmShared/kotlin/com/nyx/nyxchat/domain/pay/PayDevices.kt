package com.nyx.nyxchat.domain.pay

import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.utils.Base64Url
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import kotlin.math.min

/** The other devices of the account, as payments see them: one subscription, held by the main device, covers them all. */
interface PayDevices {

    /** Whether this device is the account's main device; an account of one device is its own main. */
    suspend fun isMain(): Boolean

    /** The ids of the linked devices of the account. Only the main device has any. */
    suspend fun linked(): List<String>

    /**
     * The DID this device speaks as for our [root]: on a linked device its own, which is the one its contacts write to, and null
     * where it has none under that root.
     */
    suspend fun ourDid(root: String): String? = root

    /** Sends the linked device [deviceId] what [take] hands over; taking it and queueing it are one write, so nothing is lost between the two. */
    suspend fun send(deviceId: String, take: suspend () -> List<SyncItem.Other>)

    companion object {
        /** An account of one device. */
        val Alone: PayDevices = object : PayDevices {
            override suspend fun isMain() = true

            override suspend fun linked(): List<String> = emptyList()

            override suspend fun send(deviceId: String, take: suspend () -> List<SyncItem.Other>) = Unit
        }
    }
}

/** What a linked device has been given: tokens of [epoch], as one `tokens` sync item carries them (protocol 7.7). */
class GivenTokens(val epoch: String, val tokens: List<ByteArray>) {
    override fun toString() = "GivenTokens(epoch=$epoch, count=${tokens.size})"
}

/** The `tokens` item of the `sync` body: `{"t":"tokens","epoch":"YYYY-MM","tokens":[<base64url>]}`. A token is bearer and carries only its month, so nothing in it names the device. */
object TokenItems {
    const val T = "tokens"

    /** Tokens one item carries: a token is a few hundred bytes, and a sync batch stays near 32 KiB. */
    const val PER_ITEM = 64

    private const val MAX_TOKEN_BYTES = 1024

    fun items(epoch: String, tokens: List<ByteArray>): List<SyncItem.Other> = tokens.chunked(PER_ITEM).map { chunk ->
        SyncItem.Other(T, JSONObject().put("t", T).put("epoch", epoch).put("tokens", JSONArray(chunk.map { Base64Url.encode(it) })).toString())
    }

    /** The tokens of [json], or null when it is not exactly an item of this kind. */
    fun parse(json: String): GivenTokens? = try {
        val body = JSONObject(json)
        val epoch = body.optString("epoch").takeIf { EPOCH.matches(it) }
        val array = body.optJSONArray("tokens")
        if (epoch == null || array == null || array.length() == 0 || array.length() > PER_ITEM) {
            null
        } else {
            val tokens = (0 until array.length()).map { i ->
                (array.opt(i) as? String)?.let(Base64Url::decode)?.takeIf { it.isNotEmpty() && it.size <= MAX_TOKEN_BYTES } ?: return null
            }
            GivenTokens(epoch, tokens)
        }
    } catch (e: JSONException) {
        null
    }

    private val EPOCH = Regex("[0-9]{4}-(0[1-9]|1[0-2])")
}

/** How the main device splits the tokens it holds among the devices of the account, by what each needs and not by a batch size. */
object TokenShares {

    /** A device with no history of marks is still given this many, enough to answer the first chats. */
    const val MIN_NEED = 64

    /**
     * What each linked device should hold in all, out of [pool] tokens the main device has (those it holds and those it gave
     * before). A device that needs less than its fair part gets its need; when the needs together exceed the pool, every device,
     * the main one included, gets the same part of its need.
     */
    fun targets(pool: Int, mainNeed: Int, needs: Map<String, Int>): Map<String, Int> {
        val total = mainNeed.toLong() + needs.values.sumOf { it.toLong() }
        if (total <= pool) return needs
        return needs.mapValues { (_, need) -> (pool.toLong() * need / total).toInt() }
    }

    fun need(markedDids: Int): Int = maxOf(markedDids, MIN_NEED)

    internal fun delta(target: Int, given: Int, free: Int): Int = min(maxOf(target - given, 0), free)
}
