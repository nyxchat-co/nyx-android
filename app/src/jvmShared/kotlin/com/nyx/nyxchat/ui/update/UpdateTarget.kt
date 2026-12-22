package com.nyx.nyxchat.ui.update

import com.nyx.nyxchat.domain.version.model.UpdateChannel

/**
 * Where an update link points: [uri], opened by [packageName] when it names an app.
 */
data class UpdateTarget(val uri: String, val packageName: String? = null)

private const val PLAY_LISTING = "https://play.google.com/store/apps/details?id="
private const val MARKET_LISTING = "market://details?id="
private const val DOWNLOAD_PAGE = "https://nyxchat.co"
private const val FALLBACK_LANGUAGE = "en"

/** The languages nyxchat.co has a download page in. */
private val SITE_LANGUAGES = setOf("en", "de", "es", "fr", "it", "ja", "ko", "pt", "ru", "sr", "zh")

/** The site language for the app language [language]: itself when the site has it, else English. */
fun siteLanguageOf(language: String?): String = language?.lowercase()?.takeIf { it in SITE_LANGUAGES } ?: FALLBACK_LANGUAGE

/**
 * Where this channel's update is: Play's listing, the listing in the store app that installed this
 * one, or [sideloadListing] when the build has one, else the download page of the app's language.
 * Compiled in; nothing the server sends decides it.
 */
fun UpdateChannel.target(language: String?, applicationId: String, sideloadListing: String? = null): UpdateTarget = when (this) {
    UpdateChannel.Play -> UpdateTarget(PLAY_LISTING + applicationId)
    is UpdateChannel.Store -> UpdateTarget(MARKET_LISTING + applicationId, packageName = installer)
    UpdateChannel.Sideload -> UpdateTarget(sideloadListing ?: "$DOWNLOAD_PAGE/${siteLanguageOf(language)}/download/")
}
