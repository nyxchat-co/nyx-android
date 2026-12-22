package com.nyx.nyxchat.ui.notification

import com.nyx.nyxchat.resources.AndroidResources
import com.nyx.nyxchat.resources.ResourceLocaleSource
import javax.inject.Inject

/** Strings in the language the user picked in Nyx, for what is shown outside a composition. */
open class AppLanguageStrings @Inject constructor(private val locale: ResourceLocaleSource) {
    open fun getString(id: Int): String = AndroidResources.string(id, locale.current)

    open fun getString(id: Int, vararg args: Any): String = getString(id).format(locale.current, *args)

    open fun getQuantityString(id: Int, quantity: Int): String = AndroidResources.plural(id, quantity, locale.current).format(locale.current, quantity)
}
