package com.nyx.nyxchat.data.network.security

import okhttp3.CertificatePinner

/**
 * Configuration for certificate pinning: a host and the pins of the certificates it may chain to.
 *
 * Every pin is enforced as written. There is no activation or expiry date to filter on at run time:
 * a device whose clock is skewed, or a build that outlives a certificate, must neither drop a pin
 * nor end up with no pinner at all.
 */
data class CertificatePinningConfig(
    val domain: String,
    val pins: List<CertificatePin>,
    val includeSubdomains: Boolean = true,
    val enforceInDebug: Boolean = false,
) {
    /** Every pin of this host, as OkHttp's [CertificatePinner] takes them. */
    fun allPins(): List<String> = pins.map { it.pin }
}

/**
 * Individual certificate pin, with a note on which certificate it is.
 */
data class CertificatePin(
    val pin: String,
    val description: String? = null,
)

/**
 * Certificate pinning configurations.
 *
 * Threat model
 * - Asset: the DIDComm transport to the Navia mediator (`BASE_URL_WEBSOCKET`), and the
 *   attachment blobs that travel to the mediator's relay.
 * - Threat actor: a network-position attacker with a CA that the device trusts — a hostile
 *   ISP, a captive portal, an enterprise MDM profile, or a state actor able to coerce a CA.
 * - Attack vector: TLS interception with a validly-chaining but attacker-controlled
 *   certificate. Without pinning, the system trust store alone would accept it.
 * - Severity: HIGH (OWASP MASVS-NETWORK-1 / CWE-295 Improper Certificate Validation).
 *
 * Mediator pin set (`mediator.nyxchat.co`)
 *
 * The mediator runs on our own VPS behind Caddy, which gets its certificate from Let's Encrypt.
 * Live chain observed 2026-11-21:
 *
 *     mediator.nyxchat.co -> YE2 (until 2028-09-02) -> Root YE (cross-signed by ISRG Root X2)
 *       -> ISRG Root X2 (cross-signed by ISRG Root X1) -> ISRG Root X1
 *
 * Every pin is the base64 SHA-256 of a certificate's SubjectPublicKeyInfo, recomputed locally with:
 *
 *     openssl x509 -in <cert>.pem -pubkey -noout \
 *       | openssl pkey -pubin -outform der \
 *       | openssl dgst -sha256 -binary | openssl enc -base64
 *
 * The certificates come from Let's Encrypt's own list, https://letsencrypt.org/certificates/
 * (`https://letsencrypt.org/certs/isrgrootx1.pem`, `.../isrg-root-x2.pem`,
 * `.../gen-y/root-ye.pem`, `.../gen-y/root-yr.pem`); the X1, X2 and YE values were also read from
 * the live TLS handshake. Roots only: a root's key is the same in its self-signed and
 * cross-signed forms, so one pin covers every path that ends at it.
 *
 * Why roots and not the leaf or an intermediate: the leaf renews about every 60 days, and Let's
 * Encrypt rotates its intermediates (the Gen-Y `YE1`..`YE3` and `YR1`..`YR3` sets) without
 * notice and picks one per issuance. Pinning either bricks the app at a renewal. The pins are the
 * four roots a Gen-Y issuance can end at: Root YE and Root YR (the EC and RSA Gen-Y roots) and
 * ISRG Root X2 and X1, which cross-sign them: a device whose trust store lacks the Gen-Y roots
 * builds the chain up to X2 or X1 and ends there. The residual risk is that any certificate
 * Let's Encrypt issues for this name satisfies the pin; Let's Encrypt only issues to whoever
 * proves control of the name, which is the accepted trade-off for a host whose certificate
 * lifecycle we do not choose.
 *
 * Rotation: re-verify this set when Let's Encrypt announces a new root, and before any release
 * after 2035-06-04 (ISRG Root X1 expires; Root X2 runs to 2040-09-17, YE and YR to 2045-09-02).
 */
object CertificatePins {
    /**
     * Navia mediator, on our own VPS behind Caddy with Let's Encrypt: the exact host
     * `mediator.nyxchat.co`, no subdomain. The WebSocket (`wss://mediator.nyxchat.co/ws`) and the
     * blob relay (`/blob/v1/<handle>`) are the same origin, so one config covers both.
     *
     * Live chain observed 2026-11-21:
     *   mediator.nyxchat.co -> YE2 -> Root YE (by X2) -> ISRG Root X2 (by X1) -> ISRG Root X1
     */
    private val LETS_ENCRYPT_ROOTS =
        listOf(
            CertificatePin(
                pin = "sha256/C5+lpZ7tcVwmwQIMcRtPbsQtWLABXhQzejna0wHFr8M=",
                description = "ISRG Root X1 (RSA-4096) - self-signed; where the chain ends on a device that trusts X1",
            ),
            CertificatePin(
                pin = "sha256/diGVwiVYbubAI3RW4hB9xU8e/CH2GnkuvVFZE8zmgzI=",
                description = "ISRG Root X2 (EC P-384) - cross-signed by X1; signs Root YE in the live chain",
            ),
            CertificatePin(
                pin = "sha256/sCkq5UWXjg+7mKu9lMhhYF5bGLsy7VI/UNW3tccdR7w=",
                description = "Root YE (EC Gen-Y root) - cross-signed by X2; root of the YE2 intermediate served today",
            ),
            CertificatePin(
                pin = "sha256/fk6IOKit1ild5647BH06ujSIq5XbCgqlbYl6ANhhi88=",
                description = "Root YR (RSA Gen-Y root) - cross-signed by X1; root of the YR1-YR3 intermediates, not served today",
            ),
        )

    val MEDIATOR_CONFIG =
        CertificatePinningConfig(
            domain = "mediator.nyxchat.co",
            pins = LETS_ENCRYPT_ROOTS,
            includeSubdomains = false,
            enforceInDebug = false,
        )

    /** The token issuer's plain-network endpoint (`pay.nyxchat.co`), behind the same Caddy and Let's Encrypt as the mediator, so the same roots. */
    val PAY_ISSUER_CONFIG =
        CertificatePinningConfig(
            domain = "pay.nyxchat.co",
            pins = LETS_ENCRYPT_ROOTS,
            includeSubdomains = false,
            enforceInDebug = false,
        )

    /**
     * Get configuration for a specific domain: an exact host match, so a subdomain, a parent
     * domain or a lookalike gets none.
     *
     * OkHttp's pinner passes a host it holds no pin for, so a host with no entry here is not
     * covered by the pinner alone: [PinnedHostGuard] refuses it on the clients that carry it, and
     * [MediatorDialPolicy] refuses it on the mediator socket. Add a config before shipping any
     * new host.
     */
    fun getConfigForDomain(domain: String): CertificatePinningConfig? = when {
        domain.equals(MEDIATOR_CONFIG.domain, ignoreCase = true) -> MEDIATOR_CONFIG
        domain.equals(PAY_ISSUER_CONFIG.domain, ignoreCase = true) -> PAY_ISSUER_CONFIG
        else -> null
    }

    /**
     * Get all configured domains
     */
    fun getAllConfigs(): List<CertificatePinningConfig> = listOf(MEDIATOR_CONFIG, PAY_ISSUER_CONFIG)

    /**
     * The pinner of a build: every pin of every config the build enforces, with no date filter. A
     * release build enforces every config; a debug build only those whose config says
     * `enforceInDebug`, so it may dial a local mediator. A config with no pin is a build error,
     * not an empty pinner.
     */
    fun pinnerFor(debug: Boolean): CertificatePinner {
        val builder = CertificatePinner.Builder()
        getAllConfigs().filter { !debug || it.enforceInDebug }.forEach { config ->
            require(config.pins.isNotEmpty()) { "No certificate pin for ${config.domain}" }
            builder.add(config.domain, *config.allPins().toTypedArray())
        }
        return builder.build()
    }
}
