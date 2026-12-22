package com.nyx.nyxchat.ui.whistles.directory

import androidx.annotation.StringRes
import com.nyx.nyxchat.R

/** The directory's kinds in the order the chip row shows them. */
internal val KIND_KEYS = listOf("media", "ngo", "public_body", "company", "union", "legal")

/** The directory's topics in the order the filters sheet shows them. */
internal val TOPIC_KEYS = listOf(
    "corruption",
    "public_procurement",
    "finance",
    "environment",
    "health",
    "food_product_safety",
    "consumer",
    "privacy_tech",
    "labour",
    "human_rights",
    "justice_police",
    "security_defence",
    "politics",
    "education",
    "transport",
)

/** Null for a kind a newer directory introduced; the screens leave such a key out. */
@StringRes
internal fun kindLabelRes(key: String): Int? = when (key) {
    "media" -> R.string.whistles_kind_media
    "ngo" -> R.string.whistles_kind_ngo
    "public_body" -> R.string.whistles_kind_public_body
    "company" -> R.string.whistles_kind_company
    "union" -> R.string.whistles_kind_union
    "legal" -> R.string.whistles_kind_legal
    else -> null
}

/** Null for a topic a newer directory introduced; the screens leave such a key out. */
@StringRes
internal fun topicLabelRes(key: String): Int? = when (key) {
    "corruption" -> R.string.whistles_topic_corruption
    "public_procurement" -> R.string.whistles_topic_public_procurement
    "finance" -> R.string.whistles_topic_finance
    "environment" -> R.string.whistles_topic_environment
    "health" -> R.string.whistles_topic_health
    "food_product_safety" -> R.string.whistles_topic_food_product_safety
    "consumer" -> R.string.whistles_topic_consumer
    "privacy_tech" -> R.string.whistles_topic_privacy_tech
    "labour" -> R.string.whistles_topic_labour
    "human_rights" -> R.string.whistles_topic_human_rights
    "justice_police" -> R.string.whistles_topic_justice_police
    "security_defence" -> R.string.whistles_topic_security_defence
    "politics" -> R.string.whistles_topic_politics
    "education" -> R.string.whistles_topic_education
    "transport" -> R.string.whistles_topic_transport
    else -> null
}
