package com.nyx.nyxchat.domain.devices

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject

class AndroidLinkDevice @Inject constructor(@ApplicationContext private val context: Context) : LinkDevice {
    override fun name(): String = android.os.Build.MODEL.orEmpty()

    override fun platform(): String = "android"

    override fun cacheDirectory(): File = context.cacheDir
}
