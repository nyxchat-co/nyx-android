package com.nyx.nyxchat.utils.logging

import androidx.annotation.VisibleForTesting
import com.nyx.nyxchat.BuildConfig
import java.util.regex.Pattern

/**
 * Centralized logging utility with security and performance features.
 *
 * Threat model
 * - Asset: DIDComm identifiers, message bodies, nonces/key material, PINs, tokens.
 * - Threat actor: anyone with ADB/logcat access to the device (co-located attacker,
 *   forensic acquisition, a malicious app reading its own crash bundles, CI log capture).
 * - Attack vector: `adb logcat` / bug reports / crash reporters harvesting app logs.
 *   Nyx sources talk to journalists and NGOs, so a single leaked peer DID can deanonymise
 *   a relationship even when the message content itself stays encrypted.
 * - Severity: HIGH (OWASP MASVS-STORAGE-2 / CWE-532 Insertion of Sensitive Information
 *   into Log File).
 *
 * Controls implemented here:
 * - [v], [d] and [i] are compiled to no-ops outside debug builds. Release binaries never
 *   emit them, and `proguard-rules.pro` additionally strips `android.util.Log.d/v/i`
 *   call sites via `-assumenosideeffects`.
 * - [w], [e] and [security] survive into release builds as a signal that something failed, but
 *   under one neutral tag and with no feature name in the text ([neutralText]): the call site's
 *   tag and message stay in debug builds only. In debug builds every message is run through
 *   [sanitize] first. [describeThrowable] renders a throwable as a sanitized one-liner for call
 *   sites that put it in a message, because stack traces and exception messages are not
 *   sanitized by the platform.
 * - [sanitize] redacts PINs, credentials, DIDs, nonce/key-sized hex blobs and message
 *   bodies. It is defence in depth: call sites are still expected to keep secrets out of
 *   the string they hand over. It reads at most [MAX_MESSAGE_LENGTH] characters, so the time
 *   it takes stays bounded, and none of its patterns recurses once per character, so a long
 *   message cannot overflow the stack of the thread that logs it.
 */
object Logger {
    private const val REDACTED = "[REDACTED]"
    private const val ELLIPSIS = "…"

    /** The one tag the warnings, errors and security events of a release build carry. */
    private const val RELEASE_TAG = "Nyx"

    private val NEUTRAL_PACKAGES = listOf("java.", "javax.", "kotlin.", "kotlinx.", "android.")

    /**
     * Number of leading characters of a DID kept in logs. Enough to tell `did:peer:` from
     * `did:key:` while dropping the identifying key material that follows.
     */
    const val DID_PREFIX_LENGTH = 12

    /**
     * Minimum run of hex characters treated as key material. 32 hex chars = a 128-bit
     * nonce; longer runs (256-bit keys, digests) are covered by the same rule.
     */
    private const val MIN_HEX_SECRET_LENGTH = 32

    /**
     * Minimum run of base64url characters treated as a secret: 22 characters encode the 16 bytes
     * of a blob id, a relay handle or a session nonce.
     */
    private const val MIN_BASE64URL_SECRET_LENGTH = 22

    /**
     * The longest message [sanitize] reads. Logcat keeps about 4 KiB of a line anyway, while an
     * exception's message, which a peer's frame can fill, may run far longer. A longer message is
     * cut to this many characters before any pattern runs, so their work stays bounded, and the
     * result ends in an ellipsis.
     */
    const val MAX_MESSAGE_LENGTH = 4_000

    // Sensitive key/value shapes to redact wholesale.
    private val SENSITIVE_PATTERNS =
        listOf(
            // Message bodies: everything after a `body:` / `body=` / `"body":` marker is
            // dropped, including any following lines — DIDComm plaintext lives there.
            Pattern.compile("\\bbody\\b\"?\\s*[:=]\\s*[\\s\\S]*", Pattern.CASE_INSENSITIVE),
            // ast-grep-ignore: regex-ascii-digits
            Pattern.compile("\\b\\d{6}\\b"), // 6-digit PINs, on Android in the digits of every script
            Pattern.compile("pin\\s*[:=]\\s*\\S+", Pattern.CASE_INSENSITIVE),
            Pattern.compile("password\\s*[:=]\\s*\\S+", Pattern.CASE_INSENSITIVE),
            Pattern.compile("token\\s*[:=]\\s*\\S+", Pattern.CASE_INSENSITIVE),
            Pattern.compile("secret\\s*[:=]\\s*\\S+", Pattern.CASE_INSENSITIVE),
            // The (?<!:) guard keeps this off `did:key:…`, which would otherwise be
            // swallowed whole and defeat the DID truncation below.
            // Deliberately NOT `\bkey`: a word boundary would stop this matching `apiKey:`,
            // `api_key=`, `signingKey:`, `secretKey` and `privateKey`, which are the shapes
            // real credentials actually arrive in. The only thing the boundary buys is
            // leaving `monkey: banana` alone — harmless over-redaction is the better trade.
            Pattern.compile("(?<!:)key\\s*[:=]\\s*\\S+", Pattern.CASE_INSENSITIVE),
            Pattern.compile("auth\\s*[:=]\\s*\\S+", Pattern.CASE_INSENSITIVE),
            Pattern.compile("seed\\s*[:=]\\s*\\S+", Pattern.CASE_INSENSITIVE),
            // Nonces, salts, raw key material and digests rendered as hex.
            Pattern.compile("\\b[0-9a-fA-F]{$MIN_HEX_SECRET_LENGTH,}\\b"),
        )

    /**
     * Members of a JSON text that carry a blob capability or a key (`docs/protocols/attachments.md`, "Mediator control frames and transport",
     * "Logging"): their value, a string with any escapes or a bare scalar, gives way to
     * `"[REDACTED]"` while the member name stays. The key-value patterns above miss them, because
     * the closing quote sits between the name and its colon.
     *
     * A string value ends at its closing quote, or at the end of the text, where a cut at
     * [MAX_MESSAGE_LENGTH] can leave it open, a backslash last included. It is read unrolled and
     * possessive, a run of plain characters and then each escape with the run after it, so the
     * match neither backtracks nor recurses once per character: an alternation inside a starred
     * group does, and overflows the stack of a JVM within a few thousand characters.
     */
    private val JSON_SECRET_MEMBER =
        Pattern.compile(
            "\"(key|token|url|upload_id|blob|digest|nonce|session)\"\\s*+:\\s*+" +
                "(?:\"[^\"\\\\]*+(?:\\\\.[^\"\\\\]*+)*+(?:\"|\\\\?\\z)|[^,}\\]\\s\"]++)",
            Pattern.CASE_INSENSITIVE,
        )

    /** The query of an http(s) URL, where V4 signatures, credentials and upload ids travel. */
    private val URL_QUERY = Pattern.compile("(https?://[^\\s\"?#]*)\\?[^\\s\"]*", Pattern.CASE_INSENSITIVE)

    /** An upload id written as a query parameter or a key-value pair. */
    private val UPLOAD_ID = Pattern.compile("upload_id\\s*[:=]\\s*\\S+", Pattern.CASE_INSENSITIVE)

    /**
     * Base64url runs of 22 characters or more: blob ids and nonces (16 bytes), keys, digests and
     * tokens (32 bytes), relay handles and UUIDs. A backstop for values that reach a message
     * outside a JSON member; it also takes other long words, which is the accepted cost.
     */
    private val BASE64URL_RUN = Regex("[A-Za-z0-9_-]{$MIN_BASE64URL_SECRET_LENGTH,}")

    /**
     * A run [BASE64URL_RUN] leaves alone: a type name of letters only that ends in `Exception` or
     * `Error`, which is what triage reads (`TimeoutCancellationException`). A random base64url value
     * ends that way about once in 64^5.
     */
    private val TYPE_NAME = Regex("[A-Za-z]+(?:Exception|Error)")

    /**
     * Decentralized identifiers. Truncated rather than fully redacted so that log lines
     * stay diagnosable ("which DID method failed?") without carrying the identifier.
     */
    private val DID_PATTERN = Regex("did:[a-zA-Z0-9]+:[A-Za-z0-9._%:\\-]+")

    /**
     * Logs a verbose message. No-op outside debug builds.
     *
     * @param tag Log tag for filtering
     * @param message Message to log (will be sanitized)
     * @param throwable Optional exception to log
     */
    fun v(
        tag: String,
        message: String,
        throwable: Throwable? = null,
    ) {
        if (!BuildConfig.DEBUG) return
        val sanitized = sanitize(message)
        if (throwable != null) {
            PlatformLog.v(tag, sanitized, throwable)
        } else {
            PlatformLog.v(tag, sanitized)
        }
    }

    /**
     * Logs a debug message. No-op outside debug builds.
     *
     * @param tag Log tag for filtering
     * @param message Message to log (will be sanitized)
     * @param throwable Optional exception to log
     */
    fun d(
        tag: String,
        message: String,
        throwable: Throwable? = null,
    ) {
        if (!BuildConfig.DEBUG) return
        val sanitized = sanitize(message)
        if (throwable != null) {
            PlatformLog.d(tag, sanitized, throwable)
        } else {
            PlatformLog.d(tag, sanitized)
        }
    }

    /**
     * Logs an info message. No-op outside debug builds.
     *
     * Informational breadcrumbs are the most common accidental carrier of identifiers
     * ("connected as did:peer:…"), so they follow the same debug-only rule as [d]/[v].
     * Anything an operator genuinely needs in release belongs in [w], [e] or [security].
     *
     * @param tag Log tag for filtering
     * @param message Message to log (will be sanitized)
     * @param throwable Optional exception to log
     */
    fun i(
        tag: String,
        message: String,
        throwable: Throwable? = null,
    ) {
        if (!BuildConfig.DEBUG) return
        val sanitized = sanitize(message)
        if (throwable != null) {
            PlatformLog.i(tag, sanitized, throwable)
        } else {
            PlatformLog.i(tag, sanitized)
        }
    }

    /**
     * Logs a warning message. Kept in release builds; always sanitized.
     *
     * @param tag Log tag for filtering
     * @param message Message to log (will be sanitized)
     * @param throwable Optional exception to log
     */
    fun w(
        tag: String,
        message: String,
        throwable: Throwable? = null,
    ) {
        if (!BuildConfig.DEBUG) {
            PlatformLog.w(RELEASE_TAG, neutralText(throwable))
            return
        }
        val sanitized = sanitize(message)
        if (throwable == null) PlatformLog.w(tag, sanitized) else PlatformLog.w(tag, sanitized, throwable)
    }

    /**
     * Logs an error message. Kept in release builds; always sanitized.
     *
     * @param tag Log tag for filtering
     * @param message Message to log (will be sanitized)
     * @param throwable Optional exception to log
     */
    fun e(
        tag: String,
        message: String,
        throwable: Throwable? = null,
    ) {
        if (!BuildConfig.DEBUG) {
            PlatformLog.e(RELEASE_TAG, neutralText(throwable))
            return
        }
        val sanitized = sanitize(message)
        if (throwable == null) PlatformLog.e(tag, sanitized) else PlatformLog.e(tag, sanitized, throwable)
    }

    /**
     * The whole text a kept warning or error has in a release build: no feature name, neither in
     * the tag nor in the line, because logcat is readable by other apps on some devices and a tag
     * such as "WhistleLink" says what the person uses. Only the type of a platform exception stays.
     */
    @VisibleForTesting
    fun neutralText(throwable: Throwable?): String {
        if (throwable == null) return "warning"
        return if (isPlatformType(throwable)) throwable.javaClass.simpleName else "failure"
    }

    /** Whether the type is Java's, Kotlin's or Android's, whose name says nothing about Nyx. */
    fun isPlatformType(throwable: Throwable): Boolean = NEUTRAL_PACKAGES.any { throwable.javaClass.name.startsWith(it) }

    /**
     * Renders a throwable as a single sanitized line.
     *
     * Passing the [Throwable] itself to [Log.w]/[Log.e] prints `toString()` plus the whole
     * stack trace verbatim — and exception messages are a routine carrier of the very data
     * this class exists to keep out of logcat: `org.json` echoes the offending document,
     * `DidCommException` echoes DIDs and envelopes, OkHttp echoes URLs. The type name is
     * what actually aids triage; the message goes through [sanitize] and the stack trace is
     * dropped. Debug builds still get the full throwable.
     *
     * @param throwable Exception to describe
     * @return `"SimpleName"` when there is no message, otherwise `"SimpleName: <sanitized>"`
     */
    @VisibleForTesting
    fun describeThrowable(throwable: Throwable): String {
        val name = throwable.javaClass.simpleName
        val message = throwable.message.orEmpty()
        return if (message.isEmpty()) name else "$name: ${sanitize(message)}"
    }

    /**
     * Logs security-related events.
     *
     * Security events are recorded in release builds too, so this deliberately uses
     * [Log.w] rather than [Log.i]: `proguard-rules.pro` strips `Log.d/v/i` call sites in
     * release, which would otherwise silently delete the security audit trail.
     *
     * @param tag Log tag for filtering
     * @param message Security event message (will be sanitized)
     */
    fun security(
        tag: String,
        message: String,
    ) {
        if (BuildConfig.DEBUG) PlatformLog.w("SECURITY_$tag", sanitize(message)) else PlatformLog.w(RELEASE_TAG, neutralText(null))
    }

    /**
     * Logs performance metrics.
     *
     * Debug-only: the underlying `Log.d` is stripped from release builds by R8, so gate it
     * explicitly here rather than pretending release timings are still recorded.
     *
     * @param tag Log tag for filtering
     * @param operation Name of the operation being measured
     * @param durationMs Duration of the operation in milliseconds
     */
    fun performance(
        tag: String,
        operation: String,
        durationMs: Long,
    ) {
        if (!BuildConfig.DEBUG) return
        PlatformLog.d("PERF_$tag", "$operation took ${durationMs}ms")
    }

    /**
     * Sanitizes a log message to remove sensitive data.
     *
     * Redacts, in order:
     * - message bodies (everything after a `body:` / `body=` / `"body":` marker)
     * - 6-digit PINs
     * - `pin` / `password` / `token` / `secret` / `key` / `auth` / `seed` key-value pairs
     * - hex runs of 32 characters or more (nonces, salts, raw keys, digests)
     * - the values of the JSON members `"key"`, `"token"`, `"url"`, `"upload_id"`, `"blob"`,
     *   `"digest"`, `"nonce"` and `"session"`, whatever their length
     * - the query of every http(s) URL, and `upload_id` key-value pairs
     * - decentralized identifiers, truncated to their first [DID_PREFIX_LENGTH] characters
     * - base64url runs of 22 characters or more (blob ids, handles, keys, digests, tokens, UUIDs),
     *   but for an exception's type name, last, so a DID keeps the method prefix it was truncated to
     *
     * A message longer than [MAX_MESSAGE_LENGTH] is cut first ([truncate]), and the result ends in
     * an ellipsis.
     *
     * This is a safety net, not a licence to log secrets: patterns cannot recognise every
     * shape a secret arrives in. Keep sensitive values out of the message in the first place.
     *
     * @param message Original message
     * @return Sanitized message
     */
    @VisibleForTesting
    fun sanitize(message: String): String {
        val truncated = message.length > MAX_MESSAGE_LENGTH
        var sanitized = if (truncated) truncate(message) else message

        SENSITIVE_PATTERNS.forEach { pattern ->
            sanitized = pattern.matcher(sanitized).replaceAll(REDACTED)
        }
        sanitized = JSON_SECRET_MEMBER.matcher(sanitized).replaceAll("\"$1\":\"$REDACTED\"")
        sanitized = URL_QUERY.matcher(sanitized).replaceAll("$1?$REDACTED")
        sanitized = UPLOAD_ID.matcher(sanitized).replaceAll(REDACTED)

        sanitized =
            DID_PATTERN.replace(sanitized) { match ->
                val did = match.value
                if (did.length <= DID_PREFIX_LENGTH) did else did.take(DID_PREFIX_LENGTH) + ELLIPSIS
            }

        sanitized = BASE64URL_RUN.replace(sanitized) { run -> if (TYPE_NAME.matches(run.value)) run.value else REDACTED }
        return if (truncated) sanitized + ELLIPSIS else sanitized
    }

    /**
     * The first [MAX_MESSAGE_LENGTH] characters of [message]. When the cut falls inside a run of
     * base64url characters, the part of the run before it goes as well: what is left of a blob id,
     * a key, a hex nonce or a PIN could be too short for the rule that recognises it.
     */
    private fun truncate(message: String): String {
        var end = MAX_MESSAGE_LENGTH
        if (isBase64Url(message[end])) {
            while (end > 0 && isBase64Url(message[end - 1])) end--
        }
        return message.substring(0, end)
    }

    private fun isBase64Url(c: Char): Boolean = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '_' || c == '-'

    /**
     * Creates a tagged logger for a specific class.
     *
     * Usage:
     * ```
     * private val logger = Logger.taggedLogger<MyClass>()
     * logger.d("Debug message")
     * ```
     *
     * @return [TaggedLogger] instance with the class name as tag
     */
    inline fun <reified T> taggedLogger(): TaggedLogger = TaggedLogger(T::class.java.simpleName)
}

/**
 * Logger with a predefined tag for convenience.
 *
 * This wrapper eliminates the need to pass the tag parameter
 * for every log call, making logging more concise.
 *
 * @property tag The log tag to use for all log calls
 */
class TaggedLogger(private val tag: String) {
    fun v(
        message: String,
        throwable: Throwable? = null,
    ) = Logger.v(tag, message, throwable)

    fun d(
        message: String,
        throwable: Throwable? = null,
    ) = Logger.d(tag, message, throwable)

    fun i(
        message: String,
        throwable: Throwable? = null,
    ) = Logger.i(tag, message, throwable)

    fun w(
        message: String,
        throwable: Throwable? = null,
    ) = Logger.w(tag, message, throwable)

    fun e(
        message: String,
        throwable: Throwable? = null,
    ) = Logger.e(tag, message, throwable)

    fun security(message: String) = Logger.security(tag, message)

    fun performance(
        operation: String,
        durationMs: Long,
    ) = Logger.performance(tag, operation, durationMs)
}
