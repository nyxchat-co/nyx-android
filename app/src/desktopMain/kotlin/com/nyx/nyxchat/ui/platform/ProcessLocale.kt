package com.nyx.nyxchat.ui.platform

import java.util.Locale

/**
 * The process's default locale, which is the app's language as on the phone: the shared formatters and Compose's own
 * components read no other. What the computer said is read before the first change.
 */
object ProcessLocale {
    /** The computer's language. */
    val computer: Locale = Locale.getDefault()

    /** The computer's way of writing dates and numbers, which also says whether its clock counts to 12 or to 24. */
    val computerFormats: Locale = Locale.getDefault(Locale.Category.FORMAT)

    private val region = Regex("[A-Za-z]{2}|[0-9]{3}")

    /**
     * [language] as the app writes it on this [computer]: in the script of the app's own words, with the computer's region,
     * which says on which day its week starts and in what order it writes a date.
     */
    fun of(language: String, computer: Locale = computerFormats): Locale {
        val builder = Locale.Builder().setLanguage(language)
        if (region.matches(computer.country)) builder.setRegion(computer.country)
        // A region alone would pick the script for a language that has two
        if (language == "zh") builder.setScript("Hans")
        return builder.build().inAppScript()
    }

    fun follow(language: Locale) = Locale.setDefault(language.inAppScript())
}
