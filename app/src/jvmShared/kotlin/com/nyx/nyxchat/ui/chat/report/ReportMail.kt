package com.nyx.nyxchat.ui.chat.report

import androidx.annotation.StringRes
import com.nyx.nyxchat.R
import java.net.URLEncoder

/** The reasons a report offers; [subject] is the English name that goes into the mail, whatever the app's language. */
enum class ReportReason(val subject: String, @StringRes val label: Int) {
    SPAM("Spam", R.string.chat_report_reason_spam),
    THREATS("Threats or harassment", R.string.chat_report_reason_threats),
    ILLEGAL("Illegal content", R.string.chat_report_reason_illegal),
    OTHER("Something else", R.string.chat_report_reason_other),
}

/**
 * A report is a mail the person sends from their own address: the app builds the link and hands it to
 * the mail app. Only the reason and what the person wrote go into it, never a name, an identifier or
 * anything from the chat, and nothing is kept.
 */
object ReportMail {
    const val ADDRESS = "report@nyxchat.co"
    const val MAX_TEXT = 1000

    /** [text] cut to [MAX_TEXT] characters without leaving half of an emoji at the end. */
    fun clamp(text: String): String {
        val cut = text.take(MAX_TEXT)
        return if (cut.length == MAX_TEXT && cut.last().isHighSurrogate()) cut.dropLast(1) else cut
    }

    fun link(reason: ReportReason, text: String): String {
        val written = text.trim()
        val body = if (written.isEmpty()) "Reason: ${reason.subject}" else "Reason: ${reason.subject}\n\n$written"
        return "mailto:$ADDRESS?subject=${encode("Report: ${reason.subject}")}&body=${encode(body.replace("\r\n", "\n").replace("\n", "\r\n"))}"
    }

    /** Opens the mail with [open], then blocks when asked to, whether or not a mail app opened. True when one did. */
    fun submit(reason: ReportReason, text: String, alsoBlock: Boolean, open: (String) -> Boolean, block: () -> Unit): Boolean {
        val opened = open(link(reason, text))
        if (alsoBlock) block()
        return opened
    }

    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
