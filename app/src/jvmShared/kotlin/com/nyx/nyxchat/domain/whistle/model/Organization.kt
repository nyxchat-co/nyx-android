package com.nyx.nyxchat.domain.whistle.model

/**
 * One entry of the signed organisation directory (see `docs/protocols/whistles.md`, "Signed directory").
 *
 * Pure domain model: no DTO, no UniFFI type leaks out of the data layer. Every instance comes
 * from a document whose Ed25519 signature verified against an embedded trust anchor.
 */
data class Organization(
    val id: String,
    val name: String,
    val description: String,
    /** One of the directory's kind keys; a key this build does not know is kept as published. */
    val kind: String,
    /** Topic keys as published, at most three; keys this build does not know are kept. */
    val topics: List<String>,
    /** Opener DID the source addresses the `whistle-open` to. */
    val did: String,
    /**
     * Absolute logo URL on the mediator origin (the data layer resolves the directory's relative
     * path), or null when the organisation has no logo. Logos never load from any other host.
     */
    val logoUrl: String?,
    val website: String?,
    val verified: Boolean,
    val verification: OrganizationVerification?,
    /** BCP 47 primary tags of the languages the organisation reads, lowercase. */
    val languages: List<String>,
    /** ISO 3166-1 alpha-2 codes, uppercase; empty means international. */
    val countries: List<String>,
    val responseTimeHint: String?,
    /** False when the organisation is not accepting new whistles. */
    val active: Boolean,
    val policyUrl: String?,
    val retentionDays: Int?,
)

data class OrganizationVerification(
    val method: String,
    val verifiedAt: String?,
    val didWeb: String?,
)

/**
 * A verified directory document: the full list plus the metadata needed for rollback
 * protection, freshness and cache revalidation.
 */
data class OrgDirectory(
    val version: Long,
    val generatedAt: String,
    /** Epoch millis of the signed `expires_at`. */
    val expiresAt: Long,
    val orgs: List<Organization>,
    /** `sig.key_id` of the trust anchor that verified this document. */
    val keyId: String,
) {
    /** True once [nowMillis] is past `expires_at` by more than the clock skew a device may have. */
    fun isExpired(nowMillis: Long): Boolean = nowMillis > expiresAt + DIRECTORY_CLOCK_SKEW_MS
}

/** How far a device clock may run ahead of the signer's before a document counts as expired. */
const val DIRECTORY_CLOCK_SKEW_MS = 24L * 60L * 60L * 1000L
