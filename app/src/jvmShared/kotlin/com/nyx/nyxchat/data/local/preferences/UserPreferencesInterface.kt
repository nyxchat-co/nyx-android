package com.nyx.nyxchat.data.local.preferences

/**
 * Interface for user preferences to enable proper testing and dependency injection
 */
interface UserPreferencesInterface {
    fun getLanguageCode(): String?
    fun saveLanguageCode(languageCode: String)
}
