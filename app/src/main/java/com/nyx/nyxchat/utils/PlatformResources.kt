package com.nyx.nyxchat.utils

/** The name a string resource goes by in the resource files, without its type. */
fun resourceEntryName(context: PlatformContext, id: Int): String = context.resources.getResourceEntryName(id)
