package com.nyx.nyxchat.di

import javax.inject.Qualifier

/** Folder under `filesDir` that holds the cached signed directory document. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class DirectoryCacheDir
