package com.nyx.nyxchat.data.localization

/**
 * Interface for locale management to enable proper testing and dependency injection
 */
interface LocaleManagerInterface {
    fun setAppLocale(languageCode: String)
}
