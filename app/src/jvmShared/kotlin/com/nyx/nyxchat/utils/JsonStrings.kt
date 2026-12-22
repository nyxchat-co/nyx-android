package com.nyx.nyxchat.utils

import org.json.JSONArray
import org.json.JSONObject

/**
 * A member that is genuinely a JSON string, or null.
 *
 * `optString` is unusable here: it coerces numbers and booleans to text and turns
 * `JSONObject.NULL` into `""`, so a `did` of `false` would sail through as `"false"`.
 */
fun JSONObject.optStringOrNull(name: String): String? = (opt(name) as? String)?.takeIf { it.isNotEmpty() }

fun JSONArray.optStringOrNull(index: Int): String? = (opt(index) as? String)?.takeIf { it.isNotEmpty() }
