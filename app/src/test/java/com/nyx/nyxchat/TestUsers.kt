package com.nyx.nyxchat

import com.nyx.nyxchat.domain.model.User

fun testUser(displayName: String = "Test User", biometricsEnabled: Boolean = false) = User(
    displayName = displayName,
    avatar = null,
    biometricsEnabled = biometricsEnabled,
)
