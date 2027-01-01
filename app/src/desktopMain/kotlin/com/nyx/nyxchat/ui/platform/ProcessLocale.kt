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

    fun follow(language: Locale) = Locale.setDefault(language.inAppScript())
}
