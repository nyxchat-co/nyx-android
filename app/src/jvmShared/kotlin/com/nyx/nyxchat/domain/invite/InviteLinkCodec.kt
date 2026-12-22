package com.nyx.nyxchat.domain.invite

import org.json.JSONException
import org.json.JSONObject
import java.net.URI
import java.net.URISyntaxException
import java.util.Base64

/**
 * The invite link: an App Link whose fragment is the QR payload, base64url without padding,
 * `https://<INVITE_HOST>/i#<payload>`.
 *
 * The payload is the exact string the QR code carries, so a link, an image and the camera all end
 * in the one scan flow and its one validator. The payload sits in the fragment on purpose: it is
 * never sent to the host, so the server that serves the install page never sees an invite.
 *
 * A query string is ignored (a messenger or a share sheet may append tracking parameters); only
 * the fragment carries anything. [decode] is the front of an exported activity and reads attacker-chosen text: it bounds its
 * input, returns null for anything that is not exactly an invite link, and never throws or logs
 * the input.
 */
object InviteLinkCodec {
    /** The host that serves the App Link's `assetlinks.json` and the install page. One place, so it can move. */
    const val INVITE_HOST = "invite.nyxchat.co"

    const val INVITE_PATH = "/i"

    /** The longest fragment taken. A real invite is about 890 characters: the DID, the name and the four members of `rk`. */
    const val MAX_FRAGMENT_LENGTH = 4096

    private const val SCHEME = "https"

    /** The link for [qrJson], the string a QR code of the same invite holds. */
    fun encode(qrJson: String): String {
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString(qrJson.toByteArray(Charsets.UTF_8))
        return "$SCHEME://$INVITE_HOST$INVITE_PATH#$payload"
    }

    /** The QR payload inside [uri], or null when [uri] is not an invite link. */
    fun decode(uri: String): String? {
        if (uri.length > MAX_URI_LENGTH) return null
        val parsed = try {
            URI(uri)
        } catch (e: URISyntaxException) {
            return null
        }
        if (parsed.scheme != SCHEME || parsed.host != INVITE_HOST) return null
        if (parsed.port != -1 || parsed.rawUserInfo != null) return null
        if (parsed.rawPath != INVITE_PATH) return null
        val fragment = parsed.rawFragment ?: return null
        if (fragment.isEmpty() || fragment.length > MAX_FRAGMENT_LENGTH) return null
        val bytes = try {
            Base64.getUrlDecoder().decode(fragment)
        } catch (e: IllegalArgumentException) {
            return null
        }
        val json = bytes.toString(Charsets.UTF_8)
        return json.takeIf { hasInviteFields(it) && !com.nyx.nyxchat.domain.devices.LinkCodec.isLink(it) }
    }

    private fun hasInviteFields(json: String): Boolean = try {
        val obj = JSONObject(json)
        REQUIRED_FIELDS.all { field -> obj.opt(field) is String }
    } catch (e: JSONException) {
        false
    }

    private val REQUIRED_FIELDS = listOf("did", "nonce", "name")

    private const val MAX_URI_LENGTH = 256 + MAX_FRAGMENT_LENGTH
}
