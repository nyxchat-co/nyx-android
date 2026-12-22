package com.nyx.nyxchat.domain.model

/**
 * Domain model representing a supported language
 */
data class Language(
    val code: String, // e.g., "en", "es", "fr"
    val displayName: String, // e.g., "English", "Español", "Français"
    val isSelected: Boolean = false,
)
