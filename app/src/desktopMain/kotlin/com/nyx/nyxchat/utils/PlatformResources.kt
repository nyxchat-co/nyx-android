package com.nyx.nyxchat.utils

import com.nyx.nyxchat.resources.AndroidResources

fun resourceEntryName(context: PlatformContext, id: Int): String = AndroidResources.entryName("string", id)
