package com.nyx.nyxchat.utils

import org.json.JSONObject

/** The member names in insertion order. `keys()` is a raw iterator in the JSON library of the desktop build. */
fun JSONObject.memberNames(): List<String> {
    val names = names() ?: return emptyList()
    return List(names.length()) { names.getString(it) }
}
