package com.nyx.nyxchat.data.directory

import com.nyx.nyxchat.domain.whistle.model.OrgDirectory
import com.nyx.nyxchat.domain.whistle.model.Organization
import com.nyx.nyxchat.domain.whistle.model.OrganizationVerification
import com.nyx.nyxchat.utils.optStringOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A directory document that has been verified and is safe to render or cache.
 *
 * [rawBytes] are the exact bytes that verified, kept so the cache can persist the signed form and
 * re-verify it on the way back out instead of trusting its own disk.
 */
class VerifiedDirectoryDocument(
    val directory: OrgDirectory,
    val rawBytes: ByteArray,
)

/**
 * A document that must not be rendered, cached, or used to open a whistle.
 *
 * `docs/protocols/whistles.md`, "Signed directory" rejects a failing document *as a whole* — there is no partial
 * acceptance, because a directory entry is the DID a source's first message gets encrypted for.
 * The message never names the offending value: it is attacker-controlled text.
 */
open class DirectoryRejectedException(message: String) : Exception(message)

/**
 * A document that verified but whose `expires_at` has passed (`docs/protocols/whistles.md`, "Signed directory").
 *
 * Nothing is forged, so this is not a signature failure: the way out is a newer document, or a
 * device clock that is right. It is only thrown when the caller passes a `freshAt`.
 */
class DirectoryExpiredException : DirectoryRejectedException("Directory has expired")

/**
 * Turns the bytes the mediator served into a verified [OrgDirectory], or refuses.
 *
 * The order is load-bearing:
 *
 * 1. parse, and read the `sig` envelope;
 * 2. canonicalise the document **without** `sig` (this is also where a float anywhere in the
 *    document is caught, before any of its values have been looked at);
 * 3. check the Ed25519 signature against a compiled-in trust anchor;
 * 4. only then look at field shapes and build domain models.
 *
 * Nothing that arrives unsigned is ever inspected for meaning, so a hostile mediator cannot reach
 * the parsing of `did` or `logo_url` at all.
 *
 * The verifier never reads a clock: the caller says what "now" is, or that expiry does not apply.
 */
@Singleton
class SignedDirectoryVerifier @Inject constructor(
    private val ed25519Verifier: Ed25519Verifier,
) {

    /**
     * Verifies [bodyBytes] and maps it to domain models.
     *
     * @param mediatorOrigin the origin every `logo_url` is resolved against; logos never load
     * from anywhere else (`docs/protocols/whistles.md`, "Signed directory").
     * @param minVersion the highest `version` this device has already verified. A verified
     * document that is older is a rollback attempt and is refused — the mediator can otherwise
     * replay a stale signed document to resurrect an organisation that has since been suspended.
     * @param freshAt epoch millis a fetched document must still be valid at. Null for a document
     * read back from the cache, which has to survive its expiry: threads already open read the
     * organisation's DID from it.
     * @throws DirectoryExpiredException when [freshAt] is past `expires_at` plus the clock skew.
     * @throws DirectoryRejectedException on any parse, signature, rollback or shape failure.
     */
    fun verify(
        bodyBytes: ByteArray,
        mediatorOrigin: String,
        minVersion: Long,
        freshAt: Long?,
    ): VerifiedDirectoryDocument {
        val root = try {
            JSONObject(String(bodyBytes, Charsets.UTF_8))
        } catch (e: JSONException) {
            throw DirectoryRejectedException("Directory body is not a JSON object")
        }

        val signature = root.optJSONObject(FIELD_SIG)
            ?: throw DirectoryRejectedException("Directory has no signature envelope")
        val algorithm = signature.optStringOrNull(FIELD_ALG)
        if (algorithm != ALG_ED25519) {
            throw DirectoryRejectedException("Unsupported signature algorithm")
        }
        val keyId = signature.optStringOrNull(FIELD_KEY_ID)
            ?: throw DirectoryRejectedException("Signature has no key id")
        val signatureValue = signature.optStringOrNull(FIELD_VALUE)
            ?: throw DirectoryRejectedException("Signature has no value")

        // Removing `sig` in place is what the signer signed over; every other member survives and
        // is read below.
        root.remove(FIELD_SIG)

        val canonical = try {
            JsonCanonicalizer.canonicalize(root)
        } catch (e: JsonCanonicalizationException) {
            throw DirectoryRejectedException("Directory cannot be canonicalised: ${e.message}")
        }

        if (!ed25519Verifier.verify(keyId, canonical, signatureValue)) {
            throw DirectoryRejectedException("Directory signature did not verify")
        }

        return VerifiedDirectoryDocument(
            directory = parseVerified(root, keyId, mediatorOrigin, minVersion, freshAt),
            rawBytes = bodyBytes,
        )
    }

    private fun parseVerified(
        root: JSONObject,
        keyId: String,
        mediatorOrigin: String,
        minVersion: Long,
        freshAt: Long?,
    ): OrgDirectory {
        val version = root.optIntegerOrNull(FIELD_VERSION)
            ?: throw DirectoryRejectedException("Directory version is missing or not an integer")
        if (version < 0) {
            throw DirectoryRejectedException("Directory version is negative")
        }
        if (version < minVersion) {
            throw DirectoryRejectedException("Directory version went backwards")
        }

        val generatedAt = root.optStringOrNull(FIELD_GENERATED_AT)
            ?: throw DirectoryRejectedException("Directory has no generated_at")
        val generatedAtMillis = parseDirectoryTimestamp(generatedAt)
            ?: throw DirectoryRejectedException("Directory generated_at is not a timestamp")
        val expiresAtMillis = root.optStringOrNull(FIELD_EXPIRES_AT)?.let(::parseDirectoryTimestamp)
            ?: throw DirectoryRejectedException("Directory expires_at is missing or not a timestamp")
        if (expiresAtMillis <= generatedAtMillis || expiresAtMillis > generatedAtMillis + MAX_VALIDITY_MS) {
            throw DirectoryRejectedException("Directory validity is out of range")
        }

        val orgsArray = root.optJSONArray(FIELD_ORGS)
            ?: throw DirectoryRejectedException("Directory has no orgs array")

        val orgs = (0 until orgsArray.length()).map { index ->
            val entry = orgsArray.optJSONObject(index)
                ?: throw DirectoryRejectedException("Directory entry is not an object")
            parseOrganization(entry, mediatorOrigin)
        }

        val duplicateIds = orgs.groupingBy { it.id }.eachCount().any { it.value > 1 }
        if (duplicateIds) {
            // Two entries under one id would make "re-fetch the entry before opening" ambiguous,
            // which is exactly the check that stops a suspended organisation being whistled to.
            throw DirectoryRejectedException("Directory has duplicate organisation ids")
        }

        val directory = OrgDirectory(
            version = version,
            generatedAt = generatedAt,
            expiresAt = expiresAtMillis,
            orgs = orgs,
            keyId = keyId,
        )
        if (freshAt != null && directory.isExpired(freshAt)) {
            throw DirectoryExpiredException()
        }
        return directory
    }

    private fun parseOrganization(entry: JSONObject, mediatorOrigin: String): Organization {
        val id = entry.optStringOrNull(FIELD_ID)
            ?: throw DirectoryRejectedException("Organisation has no id")
        if (!ORG_ID_PATTERN.matches(id)) {
            throw DirectoryRejectedException("Organisation id has the wrong shape")
        }

        val did = entry.optStringOrNull(FIELD_DID)
            ?: throw DirectoryRejectedException("Organisation has no DID")
        if (!did.startsWith(DID_PEER_2_PREFIX)) {
            throw DirectoryRejectedException("Organisation DID is not a did:peer:2")
        }

        val name = entry.optStringOrNull(FIELD_NAME)?.takeIf { it.isNotBlank() }
            ?: throw DirectoryRejectedException("Organisation has no name")

        return Organization(
            id = id,
            name = name,
            description = entry.optStringOrNull(FIELD_DESCRIPTION).orEmpty(),
            kind = entry.optStringOrNull(FIELD_KIND).orEmpty(),
            topics = entry.optStringList(FIELD_TOPICS),
            did = did,
            logoUrl = entry.optStringOrNull(FIELD_LOGO_URL)?.let { resolveLogoUrl(it, mediatorOrigin) },
            website = entry.optStringOrNull(FIELD_WEBSITE)?.let { requireWebUrl(it, FIELD_WEBSITE) },
            verified = entry.optBooleanStrict(FIELD_VERIFIED, default = false),
            verification = entry.optJSONObject(FIELD_VERIFICATION)?.let { parseVerification(it) },
            languages = entry.optStringList(FIELD_LANGUAGES).map { it.lowercase() },
            countries = entry.optStringList(FIELD_COUNTRIES).map { it.uppercase() },
            responseTimeHint = entry.optStringOrNull(FIELD_RESPONSE_TIME_HINT),
            active = entry.optBooleanStrict(FIELD_ACTIVE, default = false),
            policyUrl = entry.optStringOrNull(FIELD_POLICY_URL)?.let { requireWebUrl(it, FIELD_POLICY_URL) },
            retentionDays = entry.optIntegerOrNull(FIELD_RETENTION_DAYS)?.toInt(),
        )
    }

    private fun parseVerification(entry: JSONObject): OrganizationVerification = OrganizationVerification(
        method = entry.optStringOrNull(FIELD_METHOD)
            ?: throw DirectoryRejectedException("Verification block has no method"),
        verifiedAt = entry.optStringOrNull(FIELD_VERIFIED_AT),
        didWeb = entry.optStringOrNull(FIELD_DID_WEB),
    )

    /**
     * Resolves a directory `logo_url` against the mediator origin.
     *
     * Only a host-relative path is accepted. A protocol-relative path (`//evil.example`) or an
     * absolute URL would move the request off the pinned mediator host and turn a logo fetch into
     * a beacon that tells a third party which organisation a device is looking at.
     */
    private fun resolveLogoUrl(path: String, mediatorOrigin: String): String {
        if (!path.startsWith("/") || path.startsWith("//")) {
            throw DirectoryRejectedException("Organisation logo is not a mediator-relative path")
        }
        return mediatorOrigin.trimEnd('/') + path
    }

    /**
     * A link the UI will hand to the system browser, restricted to `http`/`https`.
     *
     * `website` and `policy_url` are the only two directory values that become a tappable outbound
     * link. Without this check a signed entry could carry `intent:`, `javascript:`, `file:` or a
     * custom scheme and turn a directory listing into a way to launch arbitrary components on the
     * source's device. Rejecting the whole document rather than dropping the field keeps the rule
     * consistent with every other shape violation here: a document that says something the app
     * must not act on is not partially usable.
     */
    private fun requireWebUrl(value: String, field: String): String {
        val scheme = value.substringBefore(':', missingDelimiterValue = "").lowercase()
        if (scheme != SCHEME_HTTP && scheme != SCHEME_HTTPS) {
            throw DirectoryRejectedException("Field '$field' is not an http or https URL")
        }
        return value
    }

    /** A member that is genuinely an integer, or null. Floats never reach here — see [verify]. */
    private fun JSONObject.optIntegerOrNull(name: String): Long? = when (val value = opt(name)) {
        is Int -> value.toLong()
        is Long -> value
        else -> null
    }

    private fun JSONObject.optBooleanStrict(name: String, default: Boolean): Boolean = when (val value = opt(name)) {
        is Boolean -> value
        null, JSONObject.NULL -> default
        else -> throw DirectoryRejectedException("Field '$name' is not a boolean")
    }

    /** An array of non-empty strings; an absent member is an empty list, a wrong shape is fatal. */
    private fun JSONObject.optStringList(name: String): List<String> {
        val array: JSONArray = when (val value = opt(name)) {
            null, JSONObject.NULL -> return emptyList()
            is JSONArray -> value
            else -> throw DirectoryRejectedException("Field '$name' is not an array")
        }
        return (0 until array.length()).map { index ->
            (array.opt(index) as? String)?.takeIf { it.isNotEmpty() }
                ?: throw DirectoryRejectedException("Field '$name' has a non-string element")
        }
    }

    private companion object {
        val ORG_ID_PATTERN = Regex("^[a-z0-9_]{3,64}$")
        const val DID_PEER_2_PREFIX = "did:peer:2"
        const val ALG_ED25519 = "Ed25519"
        const val SCHEME_HTTP = "http"
        const val SCHEME_HTTPS = "https"

        /** `expires_at` may lie at most this far after `generated_at`: 45 days. */
        const val MAX_VALIDITY_MS = 45L * 24L * 60L * 60L * 1000L

        const val FIELD_SIG = "sig"
        const val FIELD_ALG = "alg"
        const val FIELD_KEY_ID = "key_id"
        const val FIELD_VALUE = "value"
        const val FIELD_VERSION = "version"
        const val FIELD_GENERATED_AT = "generated_at"
        const val FIELD_EXPIRES_AT = "expires_at"
        const val FIELD_ORGS = "orgs"
        const val FIELD_ID = "id"
        const val FIELD_NAME = "name"
        const val FIELD_DESCRIPTION = "description"
        const val FIELD_KIND = "kind"
        const val FIELD_TOPICS = "topics"
        const val FIELD_DID = "did"
        const val FIELD_LOGO_URL = "logo_url"
        const val FIELD_WEBSITE = "website"
        const val FIELD_VERIFIED = "verified"
        const val FIELD_VERIFICATION = "verification"
        const val FIELD_LANGUAGES = "languages"
        const val FIELD_COUNTRIES = "countries"
        const val FIELD_RESPONSE_TIME_HINT = "response_time_hint"
        const val FIELD_ACTIVE = "active"
        const val FIELD_POLICY_URL = "policy_url"
        const val FIELD_RETENTION_DAYS = "retention_days"
        const val FIELD_METHOD = "method"
        const val FIELD_VERIFIED_AT = "verified_at"
        const val FIELD_DID_WEB = "did_web"
    }
}

private val TIMESTAMP_SHAPE = Regex("^([0-9]{4})-([0-9]{2})-([0-9]{2})T([0-9]{2}):([0-9]{2}):([0-9]{2})Z$")

/**
 * Epoch millis of a directory timestamp, or null when [text] is not exactly
 * `YYYY-MM-DDTHH:MM:SSZ` and a real instant.
 *
 * The signed bytes carry the spelling, so two spellings of one instant must not both pass: the
 * shape is checked before any date library sees the text, and a lenient parse (Feb 30 clamped,
 * hour 24 rolled over) is avoided by building the date from its fields. The mediator's
 * `parse_timestamp` applies the same rule; `DirectoryTimestampTest` holds the shared vectors.
 */
internal fun parseDirectoryTimestamp(text: String): Long? {
    val fields = TIMESTAMP_SHAPE.matchEntire(text)?.groupValues?.drop(1)?.map(String::toInt) ?: return null
    return try {
        LocalDateTime.of(fields[0], fields[1], fields[2], fields[3], fields[4], fields[5])
            .toInstant(ZoneOffset.UTC)
            .toEpochMilli()
    } catch (e: DateTimeException) {
        null
    }
}
