package com.nyx.nyxchat

import android.app.Application

/**
 * Test-only application class that doesn't initialize Hilt or any production dependencies.
 * This prevents KeyStore initialization issues in Robolectric tests.
 */
class TestNyxChatApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        // Intentionally empty - no Hilt, no KeyStore dependencies
    }
}
