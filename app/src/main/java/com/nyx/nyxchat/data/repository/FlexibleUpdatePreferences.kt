package com.nyx.nyxchat.data.repository

import android.content.Context
import android.content.SharedPreferences
import com.nyx.nyxchat.domain.version.repository.FlexibleUpdateDismissals
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The newest version code whose update banner was dismissed, in a plain preferences file. Only a
 * number: no name, key or message.
 */
@Singleton
class FlexibleUpdatePreferences @Inject constructor(
    @ApplicationContext private val context: Context,
) : FlexibleUpdateDismissals {

    private val prefs: SharedPreferences by lazy { context.getSharedPreferences(FILE, Context.MODE_PRIVATE) }

    override fun dismissedVersionCode(): Int = prefs.getInt(KEY_DISMISSED_VERSION_CODE, 0)

    override fun dismiss(versionCode: Int) {
        // Never lower: a dismissal of an older version must not bring a newer one's banner back
        if (versionCode > dismissedVersionCode()) prefs.edit().putInt(KEY_DISMISSED_VERSION_CODE, versionCode).apply()
    }

    private companion object {
        const val FILE = "nyx_flexible_update"
        const val KEY_DISMISSED_VERSION_CODE = "dismissed_version_code"
    }
}
