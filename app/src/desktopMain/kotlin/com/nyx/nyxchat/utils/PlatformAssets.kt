package com.nyx.nyxchat.utils

fun readAsset(context: PlatformContext, name: String): String = checkNotNull(PlatformContext::class.java.classLoader.getResourceAsStream("assets/$name")).use { it.readBytes().decodeToString() }
