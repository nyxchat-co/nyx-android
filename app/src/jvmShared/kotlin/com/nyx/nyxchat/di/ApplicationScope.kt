package com.nyx.nyxchat.di

import javax.inject.Qualifier

/**
 * Qualifier for the coroutine scope that lives as long as the process. Work that a lock, a screen
 * closing or a ViewModel being cleared must not cancel runs here.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope
