package com.nyx.nyxchat

import android.app.Application

/**
 * Test application that replaces the main application during tests.
 * This prevents KeyStore initialization issues in unit tests.
 */
class TestApplication : Application()
