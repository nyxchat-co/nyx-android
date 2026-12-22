package com.nyx.nyxchat.ui.platform

import java.util.Locale

/**
 * [this] with the script the app's own strings are in: Serbian is Latin there (`values-sr`), where
 * the locale's default script is Cyrillic, so a bare `sr` names its weekdays and months in Latin
 * too.
 */
fun Locale.inAppScript(): Locale = if (language == "sr" && script.isEmpty()) Locale.forLanguageTag("sr-Latn") else this
