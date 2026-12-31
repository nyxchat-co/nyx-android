package com.nyx.nyxchat.data.attachments.export

import android.text.format.DateFormat
import com.nyx.nyxchat.R
import com.nyx.nyxchat.data.attachments.crypto.FilenameSanitizer
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.ui.notification.AppLanguageStrings
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The name a shared copy shows in the other app: the item's sanitised file name, or for an item
 * without one `Nyx photo 2026-12-16 19.58.jpg`, the kind's word and the time of the share in the
 * user's locale format. Never a contact, a conversation or an id.
 */
internal object ShareFileName {

    /**
     * [of] with the kind's word and the time written in the app's language: below API 33 the application's own
     * resources are in the phone's.
     */
    fun inAppLanguage(strings: AppLanguageStrings, filename: String?, kind: AttachmentKind, extension: String?, now: Instant, zone: ZoneId): String {
        val locale = strings.locale()
        val kindWord = when (kind) {
            AttachmentKind.IMAGE -> R.string.attachment_share_name_photo
            AttachmentKind.VIDEO -> R.string.attachment_share_name_video
            AttachmentKind.VOICE -> R.string.attachment_share_name_voice
            AttachmentKind.FILE -> R.string.attachment_share_name_file
        }
        return of(filename, extension, strings.getString(kindWord), now, zone, locale, DateFormat.getBestDateTimePattern(locale, "yyyyMMdd HHmm"))
    }

    /**
     * @param filename the item's own name, if it has one
     * @param extension the extension of the claimed type, if the policy knows one
     * @param kindWord the localised "Nyx photo", "Nyx video", ...
     * @param datePattern the locale's best pattern for year, month, day, hour and minute
     */
    fun of(
        filename: String?,
        extension: String?,
        kindWord: String,
        now: Instant,
        zone: ZoneId,
        locale: Locale,
        datePattern: String,
    ): String {
        val named = !filename.isNullOrBlank()
        var name = if (named) {
            FilenameSanitizer.sanitize(filename.orEmpty())
        } else {
            val stamp = DateTimeFormatter.ofPattern(datePattern, locale).withZone(zone).format(now)
                .replace('/', '-')
                .replace(':', '.')
                .replace(",", "")
            "$kindWord $stamp"
        }
        if (extension != null && (!named || name.substringAfterLast('.', "").isEmpty())) name += ".$extension"
        return FilenameSanitizer.sanitize(name)
    }
}
