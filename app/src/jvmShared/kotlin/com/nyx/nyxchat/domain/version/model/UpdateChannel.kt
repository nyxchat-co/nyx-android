package com.nyx.nyxchat.domain.version.model

/** Where this install came from, which decides where its update comes from. */
sealed interface UpdateChannel {

    /** Installed by Google Play: updated through Play's in-app flow. */
    data object Play : UpdateChannel

    /** Installed by another store app, [installer] being its package: updated through its listing. */
    data class Store(val installer: String) : UpdateChannel

    /** Installed from a file, by adb or with no installer: updated from the download page. */
    data object Sideload : UpdateChannel

    companion object {
        const val PLAY_PACKAGE = "com.android.vending"

        /** System and file-manager installers that put a downloaded file on the phone, none of them a store. */
        private val FILE_INSTALLERS = setOf(
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.google.android.apps.nbu.files",
            "com.android.shell",
        )

        /** The channel of an install whose installer package is [installer], or null for none. */
        fun of(installer: String?): UpdateChannel = when {
            installer.isNullOrBlank() || installer in FILE_INSTALLERS -> Sideload
            installer == PLAY_PACKAGE -> Play
            else -> Store(installer)
        }
    }
}
