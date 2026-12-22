package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.utils.Base64Url
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** A bundle of the device [owner] that lets the recipient of a `devices` row start a session to it; it carries no identity key, the list does. */
class DeviceBundle(val owner: String, val otk: ByteArray, val kem: ByteArray, val caps: Int) {
    override fun toString(): String = "DeviceBundle([REDACTED])"
}

/** The body of a `navia/1.0/devices` row: the signed list as it travels and the bundles of the devices it adds. */
class DevicesFrame(val list: ByteArray, val bundles: List<DeviceBundle>) {
    override fun toString(): String = "DevicesFrame(bundles=${bundles.size})"
}

/** The body of a `navia/1.0/spare` row: a bundle parked for a session to start from. */
class SpareFrame(val otk: ByteArray, val kem: ByteArray, val caps: Int) {
    override fun toString(): String = "SpareFrame([REDACTED])"
}

/**
 * The `navia/1.0/devices` and `navia/1.0/spare` frames (protocol 7.6). Both are quiet: they leave
 * only behind a frame the user's own action sent to the same DID.
 */
object DeviceFrames {

    const val TYPE_DEVICES = "https://didcomm.org/navia/1.0/devices"
    const val TYPE_SPARE = "https://didcomm.org/navia/1.0/spare"

    /** The most devices a list names, so the most bundles a row carries. */
    const val MAX_LINKED = 4

    /** The largest list blob a row may carry, in bytes: four devices of up to 2048 bytes of DID each, and the rest. */
    const val MAX_LIST_BYTES = 9_000

    private const val FIELD_LIST = "list"
    private const val FIELD_BUNDLES = "bundles"
    private const val FIELD_OWNER = "owner"

    fun devicesBody(frame: DevicesFrame): JSONObject = JSONObject()
        .put(FIELD_LIST, Base64Url.encode(frame.list))
        .put(
            FIELD_BUNDLES,
            JSONArray().apply {
                for (bundle in frame.bundles) {
                    put(
                        JSONObject()
                            .put(FIELD_OWNER, bundle.owner)
                            .put(PeerBundle.FIELD_OTK, Base64Url.encode(bundle.otk))
                            .put(PeerBundle.FIELD_KEM, Base64Url.encode(bundle.kem))
                            .put(PeerBundle.FIELD_CAPS, bundle.caps),
                    )
                }
            },
        )

    fun spareBody(frame: SpareFrame): JSONObject = JSONObject()
        .put(PeerBundle.FIELD_OTK, Base64Url.encode(frame.otk))
        .put(PeerBundle.FIELD_KEM, Base64Url.encode(frame.kem))
        .put(PeerBundle.FIELD_CAPS, frame.caps)

    /** The frame [body] holds, or null when it is to be dropped: a list that is not base64url within [MAX_LIST_BYTES], more than [MAX_LINKED] bundles or one that is malformed. */
    fun parseDevices(body: JSONObject?): DevicesFrame? {
        if (body == null) return null
        val list = Base64Url.decode(body.opt(FIELD_LIST) as? String ?: return null)?.takeIf { it.size in 1..MAX_LIST_BYTES } ?: return null
        val array = body.opt(FIELD_BUNDLES) as? JSONArray ?: JSONArray()
        if (array.length() > MAX_LINKED) return null
        val bundles = (0 until array.length()).map { index ->
            val entry = array.opt(index) as? JSONObject ?: return null
            val owner = (entry.opt(FIELD_OWNER) as? String)?.takeIf { it.isNotBlank() } ?: return null
            val keys = keysOf(entry) ?: return null
            DeviceBundle(owner, keys.otk, keys.kem, keys.caps)
        }
        return DevicesFrame(list, bundles)
    }

    fun parseSpare(body: JSONObject?): SpareFrame? = body?.let(::keysOf)

    private fun keysOf(body: JSONObject): SpareFrame? {
        val otk = Base64Url.decode(body.opt(PeerBundle.FIELD_OTK) as? String ?: return null, PeerBundle.KEY_BYTES) ?: return null
        val kem = Base64Url.decode(body.opt(PeerBundle.FIELD_KEM) as? String ?: return null, PeerBundle.KEM_BYTES) ?: return null
        val caps = (body.opt(PeerBundle.FIELD_CAPS) as? Int)?.takeIf { it in 0..PeerBundle.MAX_CAPS } ?: return null
        return SpareFrame(otk, kem, caps)
    }

    /** The DIDComm document of a [type] frame with [body] from [from] to [to], under a fresh id. */
    fun frameOf(type: String, body: String, from: String, to: String, id: String = UUID.randomUUID().toString()): String = JSONObject().apply {
        put("id", id)
        put("type", type)
        put("from", from)
        put("to", JSONArray().put(to))
        put("body", JSONObject(body))
    }.toString()
}
