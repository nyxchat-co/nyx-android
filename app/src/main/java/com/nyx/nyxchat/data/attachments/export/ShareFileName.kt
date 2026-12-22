package com.nyx.nyxchat.data.attachments.export

import com.nyx.nyxchat.data.attachments.crypto.FilenameSanitizer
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
