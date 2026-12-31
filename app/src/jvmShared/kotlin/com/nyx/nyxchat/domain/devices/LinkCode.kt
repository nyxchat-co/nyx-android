package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.model.InviteKeys
import com.nyx.nyxchat.domain.model.JsonText
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import org.json.JSONObject

/**
 * The code a device that wants to join an account shows (protocol 7.6, "Link code"): its link DID,
 * a nonce, the privacy level it runs at, its platform and the short bundle a session to the link DID
 * starts from. The ML-KEM key is parked with the mediator under [did].
 */
class LinkCode(
    val did: String,
    val nonce: String,
    val level: PrivacyLevel,
    val platform: String,
    val keys: InviteKeys,
) {
    override fun toString(): String = "LinkCode([REDACTED])"
}

/** Writes and reads the link code. Only the Linked devices screen reads one: every other scanner sends [isLink] codes away. */
object LinkCodec {

    const val KIND = "link"

    /** How long a shown code can start a join. */
    const val VALIDITY_SECONDS = 600L

    /** When the code on show is made anew, so the picture the other device scans is never one that has lapsed. */
    const val RENEW_SECONDS = VALIDITY_SECONDS - 60

    /** How long the main device waits for the new device's `link-accept` after it sent `link`. */
    const val ACCEPT_SECONDS = 120L

    /** How long the snapshot may go without a chunk leaving the main device's queue before the link fails. */
    const val SNAPSHOT_STALL_SECONDS = 90L

    /** How long the new device waits for the next step of the snapshot (the pair, then each chunk) before its join fails. */
    const val JOIN_STALL_SECONDS = 180L

    /** How long the new device may take to file the snapshot it received. */
    const val JOIN_IMPORT_SECONDS = 300L

    /** How long the new device, the account filed, tries to have its first DID on the lists of the main device before its join fails. */
    const val JOIN_CONFIRM_SECONDS = 900L

    /** How long a device that gives up a join it had filed tries to tell the main device, before it erases itself. */
    const val LEFT_SECONDS = 600L

    /** How long the main device waits, once the snapshot is out, for the new device to report its first DID: the new device's own limits and a margin to mint. */
    const val READY_SECONDS = JOIN_STALL_SECONDS + JOIN_IMPORT_SECONDS + 120L

    private const val VERSION = 1
    private const val NONCE_CHARS = 32
    private const val MAX_DID = 2048
    private const val MAX_PLATFORM = 16
    private const val MAX_CODE = 4096

    private val NONCE = Regex("^[0-9a-f]{$NONCE_CHARS}$")
    private val PLATFORM = Regex("^[a-z0-9-]{1,$MAX_PLATFORM}$")

    fun encode(code: LinkCode): String = JSONObject()
        .put("v", VERSION)
        .put("kind", KIND)
        .put("did", code.did)
        .put("nonce", code.nonce)
        .put("level", levelName(code.level))
        .put("platform", code.platform)
        .put("rk", code.keys.encoded())
        .toString()

    /** Whether [text] is JSON that calls itself a link code, however well formed: what every other scanner refuses. */
    fun isLink(text: String): Boolean = text.length <= MAX_CODE && JsonText.objectOf(text)?.opt("kind") == KIND

    /** The code [text] holds, or null for anything that is not exactly one. */
    fun parse(text: String): LinkCode? {
        if (text.length > MAX_CODE) return null
        val json = JsonText.objectOf(text) ?: return null
        if (json.opt("v") != VERSION || json.opt("kind") != KIND) return null
        val did = (json.opt("did") as? String)?.takeIf { it.startsWith("did:") && it.length <= MAX_DID && '#' !in it } ?: return null
        val nonce = (json.opt("nonce") as? String)?.takeIf { NONCE.matches(it) } ?: return null
        val level = levelOf(json.opt("level") as? String) ?: return null
        val platform = (json.opt("platform") as? String)?.takeIf { PLATFORM.matches(it) } ?: return null
        val keys = InviteKeys.decode(json.optJSONObject("rk")) ?: return null
        return LinkCode(did, nonce, level, platform, keys)
    }

    fun levelName(level: PrivacyLevel): String = when (level) {
        PrivacyLevel.STANDARD -> "standard"
        PrivacyLevel.TOR -> "medium"
        PrivacyLevel.MAXIMUM -> "maximum"
    }

    fun levelOf(name: String?): PrivacyLevel? = PrivacyLevel.entries.firstOrNull { levelName(it) == name }
}
