package com.nyx.nyxchat.ui.whistles.directory

import androidx.annotation.StringRes
import com.nyx.nyxchat.R
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.FormatStyle
import java.util.Locale

/**
 * How the directory verified an organisation (`docs/protocols/whistles.md`, "Signed directory", `verification.method`).
 *
 * The directory publishes the method as free text. The screen shows a sentence per known method
 * instead, so the reader sees what the check meant rather than the directory's own vocabulary.
 */
enum class OrgVerificationMethod {
    /** `manual`: the Nyx team onboarded and checked the organisation itself (Phase 1). */
    MANUAL,

    /** `did:web`: the organisation proved control of its own web domain (Phase 2). */
    DID_WEB,

    /**
     * Any method this version does not recognise. Its label states only what always holds: the
     * entry comes from the signed Nyx directory.
     */
    OTHER,
}

/**
 * Reads the directory's `verification.method`, case- and whitespace-insensitively.
 *
 * @return null when the directory published no method, so the screen leaves the line out.
 */
internal fun verificationMethodOf(raw: String?): OrgVerificationMethod? {
    val method = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
    return when (method) {
        METHOD_MANUAL -> OrgVerificationMethod.MANUAL
        METHOD_DID_WEB, METHOD_DID_WEB_UNDERSCORE -> OrgVerificationMethod.DID_WEB
        else -> OrgVerificationMethod.OTHER
    }
}

/** The sentence the detail screen shows for this method. */
@StringRes
fun OrgVerificationMethod.labelRes(): Int = when (this) {
    OrgVerificationMethod.MANUAL -> R.string.whistles_directory_verification_manual
    OrgVerificationMethod.DID_WEB -> R.string.whistles_directory_verification_did_web
    OrgVerificationMethod.OTHER -> R.string.whistles_directory_verification_other
}

/**
 * Reads the directory's `verification.verified_at` as a calendar day.
 *
 * The day is taken in the offset the directory published (UTC per spec) and kept there, so a
 * verification stamped 00:00Z reads as that same day on a device in the Americas. A plain
 * `yyyy-MM-dd` date is accepted as well.
 *
 * @return null for a missing or unreadable value, so the screen hides the line rather than
 *   printing whatever text the directory sent.
 */
internal fun parseVerificationDate(raw: String?): LocalDate? {
    val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return try {
        OffsetDateTime.parse(value).toLocalDate()
    } catch (timestampError: DateTimeParseException) {
        try {
            LocalDate.parse(value)
        } catch (dateError: DateTimeParseException) {
            null
        }
    }
}

/** A verification day as the reader's locale writes a medium-length date, without a time. */
internal fun formatVerificationDate(date: LocalDate, locale: Locale): String = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(date)

private const val METHOD_MANUAL = "manual"
private const val METHOD_DID_WEB = "did:web"
private const val METHOD_DID_WEB_UNDERSCORE = "did_web"
