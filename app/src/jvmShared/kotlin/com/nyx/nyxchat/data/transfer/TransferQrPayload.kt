package com.nyx.nyxchat.data.transfer

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader
import java.net.Inet4Address
import java.net.InetAddress
import java.util.Base64

/** One `ip:port` of the old phone. [address] is a literal IPv4, never resolved through DNS. */
data class TransferEndpoint(val address: Inet4Address, val port: Int) {
    /** The `ip:port` text. Not for logs. */
    fun text(): String = "${address.hostAddress}:$port"
}

/**
 * The content of the transfer QR code: `{v:1, addrs:[ip:port...], pk, sid, psk, exp}` as JSON, then
 * base64url without padding. [pk] is the old phone's ephemeral X25519 public key (32 bytes), [sid]
 * the session id (16), [psk] the secret the QR proves knowledge of (16), [expMillis] the expiry in
 * unix milliseconds (now + 120 s).
 *
 * [parse] is strict: bounded sizes, at most [MAX_ADDRS] addresses, exact field set, every address
 * a literal IPv4 that the [AddressPolicy] allows. One refused address refuses the whole code.
 * Holds secrets: `toString` says nothing, and [zero] wipes [psk].
 */
class TransferQrPayload(
    val addrs: List<TransferEndpoint>,
    val pk: ByteArray,
    val sid: ByteArray,
    val psk: ByteArray,
    val expMillis: Long,
) {
    /** The QR text. Its UTF-8 bytes are the first part of the pairing transcript. */
    fun encode(): String {
        val json = JsonObject().apply {
            addProperty("v", VERSION)
            add("addrs", com.google.gson.JsonArray().also { arr -> addrs.forEach { arr.add(it.text()) } })
            addProperty("pk", b64(pk))
            addProperty("sid", b64(sid))
            addProperty("psk", b64(psk))
            addProperty("exp", expMillis)
        }
        return b64(json.toString().toByteArray(Charsets.UTF_8))
    }

    fun zero() {
        psk.fill(0)
    }

    override fun toString() = "TransferQrPayload"

    companion object {
        const val VERSION = 1
        const val MAX_ADDRS = 8
        const val TTL_MILLIS = 120_000L

        /** A code that claims to live longer than this (plus [SKEW_MILLIS]) is refused. */
        const val MAX_LIFETIME_MILLIS = 600_000L

        /**
         * Tolerated difference between the two phones' clocks. The old phone enforces the real 120 s
         * window on its own monotonic clock; the new phone only refuses a code that is plainly stale.
         */
        const val SKEW_MILLIS = 600_000L
        const val MAX_QR_CHARS = 1024
        private const val MAX_JSON_BYTES = 768
        private const val MAX_ADDR_CHARS = 21
        private val KEYS = setOf("v", "addrs", "pk", "sid", "psk", "exp")

        /** The payload of [qr], or null when it is malformed, expired at [nowMillis], or names an address [policy] refuses. */
        fun parse(qr: String, nowMillis: Long, policy: AddressPolicy): TransferQrPayload? = try {
            parseOrThrow(qr, nowMillis, policy)
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: java.io.IOException) {
            null
        } catch (_: com.google.gson.JsonParseException) {
            null
        } catch (_: IllegalStateException) {
            null
        } catch (_: ClassCastException) {
            null
        } catch (_: NumberFormatException) {
            null
        }

        private fun parseOrThrow(qr: String, nowMillis: Long, policy: AddressPolicy): TransferQrPayload? {
            if (qr.isEmpty() || qr.length > MAX_QR_CHARS) return null
            val raw = Base64.getUrlDecoder().decode(qr)
            if (raw.isEmpty() || raw.size > MAX_JSON_BYTES) return null
            val obj = readStrictObject(String(raw, Charsets.UTF_8)) ?: return null
            if (obj.keySet() != KEYS) return null
            if (obj.num("v") != VERSION.toLong()) return null
            val exp = obj.num("exp") ?: return null
            if (exp <= nowMillis - SKEW_MILLIS || exp - nowMillis > MAX_LIFETIME_MILLIS + SKEW_MILLIS) return null
            val pk = obj.bytes("pk", 32) ?: return null
            val sid = obj.bytes("sid", 16) ?: return null
            val psk = obj.bytes("psk", 16) ?: return null
            val arr = obj.get("addrs").takeIf { it.isJsonArray }?.asJsonArray ?: return null
            if (arr.size() == 0 || arr.size() > MAX_ADDRS) return null
            val endpoints = arr.map { el ->
                val prim = el.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString } ?: return null
                parseEndpoint(prim.asString, policy) ?: return null
            }
            return TransferQrPayload(endpoints, pk, sid, psk, exp)
        }

        private fun readStrictObject(json: String): JsonObject? {
            val reader = JsonReader(StringReader(json))
            reader.strictness = Strictness.STRICT
            val element = JsonParser.parseReader(reader)
            // parseReader relaxes the reader while it reads, so trailing text is checked on its own.
            return if (element.isJsonObject && strictTrailingEmpty(json)) element.asJsonObject else null
        }

        private fun strictTrailingEmpty(json: String): Boolean {
            val reader = JsonReader(StringReader(json))
            reader.strictness = Strictness.STRICT
            reader.skipValue()
            return reader.peek() == JsonToken.END_DOCUMENT
        }

        private fun JsonObject.num(key: String): Long? {
            val p = get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber } ?: return null
            val text = p.asString
            return if (text.all { it.isDigit() } && text.length <= 15) text.toLong() else null
        }

        private fun JsonObject.bytes(key: String, size: Int): ByteArray? {
            val p = get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString } ?: return null
            val s = p.asString
            if (s.length > 64) return null
            val b = Base64.getUrlDecoder().decode(s)
            return b.takeIf { it.size == size }
        }

        private fun parseEndpoint(text: String, policy: AddressPolicy): TransferEndpoint? {
            if (text.length > MAX_ADDR_CHARS) return null
            val halves = text.split(':')
            if (halves.size != 2) return null
            val octets = halves[0].split('.')
            if (octets.size != 4) return null
            val bytes = ByteArray(4)
            for ((i, o) in octets.withIndex()) {
                if (o.isEmpty() || o.length > 3 || !o.all { it in '0'..'9' }) return null
                if (o.length > 1 && o[0] == '0') return null
                val n = o.toInt()
                if (n > 255) return null
                bytes[i] = n.toByte()
            }
            val port = halves[1]
            if (port.isEmpty() || port.length > 5 || !port.all { it in '0'..'9' } || (port.length > 1 && port[0] == '0')) return null
            val p = port.toInt()
            if (p !in 1..65535) return null
            val address = InetAddress.getByAddress(bytes) as Inet4Address
            return if (policy.allows(address)) TransferEndpoint(address, p) else null
        }

        private fun b64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}
