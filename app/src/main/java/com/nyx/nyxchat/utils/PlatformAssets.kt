package com.nyx.nyxchat.utils

fun readAsset(context: PlatformContext, name: String): String = context.applicationContext.assets.open(name).bufferedReader().use { it.readText() }
