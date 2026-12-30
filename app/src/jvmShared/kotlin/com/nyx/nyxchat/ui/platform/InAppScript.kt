package com.nyx.nyxchat.ui.platform

import java.util.Locale

/**
 * [this] with the script the app's own strings are in: Serbian is Latin in Nyx, where Android reads
 * a bare `sr` as Cyrillic, and a phone may be set to Cyrillic.
 */
fun Locale.inAppScript(): Locale = if (language == "sr" && script != "Latn") Locale.Builder().setLocale(this).setScript("Latn").build() else this
