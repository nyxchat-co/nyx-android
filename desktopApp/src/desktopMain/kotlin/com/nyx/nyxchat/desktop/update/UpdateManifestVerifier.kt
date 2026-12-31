package com.nyx.nyxchat.desktop.update

import com.nyx.nyxchat.data.directory.Ed25519Verifier
import com.nyx.nyxchat.data.directory.JsonCanonicalizationException
import com.nyx.nyxchat.data.directory.JsonCanonicalizer
import com.nyx.nyxchat.data.directory.parseDirectoryTimestamp
import com.nyx.nyxchat.domain.whistle.model.DIRECTORY_CLOCK_SKEW_MS
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject

internal const val MAX_MANIFEST_BYTES = 64 * 1024
internal const val MAX_UPDATE_FILE_BYTES = 512L * 1024 * 1024

/** The names the updates folder keeps for itself; no signed file may take one. */
internal const val MANIFEST_NAME = "desktop.json"
internal const val PART_SUFFIX = ".part"

/** The file of one system, as the manifest names it. */
data class UpdateFile(val name: String, val size: Long, val sha256: String)

/** A verified manifest, narrowed to the file of the system that asked. */
data class UpdateManifest(val build: Long, val version: String, val file: UpdateFile)

/** A manifest or a download that must not be used. The message is a fixed reason, never text from the network. */
class UpdateRejectedException(reason: String) : Exception(reason)

/**
 * The signed manifest of a desktop release, in the envelope of the signed organisation directory: Ed25519 over the RFC 8785
 * form of the document without `sig`. Nothing in it is read for meaning before the signature holds.
 */
class UpdateManifestVerifier @Inject constructor(
    private val anchors: UpdateTrustAnchors,
    private val ed25519: Ed25519Verifier,
) {
    /**
     * @param system the key of this computer's file, as [com.nyx.nyxchat.desktop.systemName] names it
     * @param runningBuild the manifest's build must be above it
     * @param announcedBuild the build the mediator announced: an older manifest is one it holds back
     * @param now epoch millis the manifest must not have lapsed at
     * @throws UpdateRejectedException when the manifest fails any check
     */
    fun verify(body: ByteArray, system: String, runningBuild: Long, announcedBuild: Long, now: Long): UpdateManifest {
        if (body.size > MAX_MANIFEST_BYTES) reject("the manifest is too large")
        // The parser and the canonical form both recurse, and both run before the signature holds
        val root = try {
            JSONObject(String(body, Charsets.UTF_8)).also(::checkSignature)
        } catch (e: JSONException) {
            reject("the manifest is not a JSON object")
        } catch (e: StackOverflowError) {
            reject("the manifest is nested too deep")
        }

        if (root.opt("type") != MANIFEST_TYPE) reject("the document is not an update manifest")
        val build = root.integer("build")
        if (build <= runningBuild) reject("the build is not newer than this one")
        if (build < announcedBuild) reject("the build is older than the announced one")
        val generatedAt = root.timestamp("generated_at")
        val expiresAt = root.timestamp("expires_at")
        if (expiresAt <= generatedAt || expiresAt - generatedAt > MAX_VALIDITY_MS) reject("the validity is out of range")
        if (now > expiresAt + DIRECTORY_CLOCK_SKEW_MS) reject("the manifest has expired")

        val file = root.optJSONObject("files")?.optJSONObject(system) ?: reject("there is no file for this system")
        return UpdateManifest(build, root.text("version"), parseFile(file))
    }

    private fun checkSignature(root: JSONObject) {
        val signature = root.optJSONObject("sig") ?: reject("the manifest is not signed")
        if (signature.opt("alg") != "Ed25519") reject("the signature algorithm is not Ed25519")
        val key = anchors.publicKeyFor(signature.text("key_id")) ?: reject("the signing key is not trusted")
        root.remove("sig")
        val signed = try {
            JsonCanonicalizer.canonicalize(root)
        } catch (e: JsonCanonicalizationException) {
            reject("the manifest cannot be canonicalised")
        }
        if (!ed25519.verifyWith(key, signed, signature.text("value"))) reject("the signature does not verify")
    }

    private fun parseFile(entry: JSONObject): UpdateFile {
        val name = entry.text("name")
        if (!FILE_NAME.matches(name) || ".." in name || name == MANIFEST_NAME || name.endsWith(PART_SUFFIX)) reject("the file name is not allowed")
        val size = entry.integer("size")
        if (size !in 1..MAX_UPDATE_FILE_BYTES) reject("the file size is out of range")
        val sha256 = entry.text("sha256")
        if (!SHA_256.matches(sha256)) reject("the file hash is not a SHA-256")
        return UpdateFile(name, size, sha256)
    }

    private fun JSONObject.text(name: String): String = opt(name) as? String ?: reject("a text field is missing")

    private fun JSONObject.integer(name: String): Long = when (val value = opt(name)) {
        is Int -> value.toLong()
        is Long -> value
        else -> reject("a number field is missing")
    }

    private fun JSONObject.timestamp(name: String): Long = parseDirectoryTimestamp(text(name)) ?: reject("a timestamp is not valid")

    private fun reject(reason: String): Nothing = throw UpdateRejectedException(reason)

    private companion object {
        const val MANIFEST_TYPE = "nyx-desktop-update/1"
        const val MAX_VALIDITY_MS = 180L * 24 * 60 * 60 * 1000

        /** The mediator's allow-list, without a leading or trailing dot and short enough for every file system. */
        val FILE_NAME = Regex("[A-Za-z0-9_-](?:[A-Za-z0-9._-]{0,126}[A-Za-z0-9_-])?")
        val SHA_256 = Regex("[0-9a-f]{64}")
    }
}
