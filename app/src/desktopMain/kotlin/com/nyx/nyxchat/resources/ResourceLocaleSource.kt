package com.nyx.nyxchat.resources

import java.util.Locale

/** The language the person picked, for text produced outside a composition. */
interface ResourceLocaleSource {
    val current: Locale
}
