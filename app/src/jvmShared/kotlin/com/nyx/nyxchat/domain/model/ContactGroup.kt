package com.nyx.nyxchat.domain.model

/**
 * Domain model representing a group of contacts organized alphabetically.
 * Used in the New Contact screen to display contacts grouped by first letter.
 */
data class ContactGroup(
    val letter: String,
    val contacts: List<Contact>,
)
