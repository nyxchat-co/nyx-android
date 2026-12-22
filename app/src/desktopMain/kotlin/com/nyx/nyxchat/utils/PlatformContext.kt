package com.nyx.nyxchat.utils

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.nyx.nyxchat.resources.AndroidResources
import com.nyx.nyxchat.resources.LocalResourceLocale
import java.util.Locale

class PlatformContext(private val locale: Locale) {
    fun getString(id: Int): String = AndroidResources.string(id, locale)

    fun getString(id: Int, vararg args: Any): String = String.format(locale, AndroidResources.string(id, locale), *args)
}

@Composable
fun rememberPlatformContext(): PlatformContext {
    val locale = LocalResourceLocale.current
    return remember(locale) { PlatformContext(locale) }
}
