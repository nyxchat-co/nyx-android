package com.nyx.nyxchat.domain.version.repository

/** The newest version code whose banner the user dismissed, so the same version does not nag again. */
interface FlexibleUpdateDismissals {

    /** 0 while nothing was dismissed. */
    fun dismissedVersionCode(): Int

    fun dismiss(versionCode: Int)
}
