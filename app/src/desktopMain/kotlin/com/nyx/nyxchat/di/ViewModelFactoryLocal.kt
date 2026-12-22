package com.nyx.nyxchat.di

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.ViewModelProvider
import javax.inject.Provider

val LocalViewModelFactory =
    staticCompositionLocalOf<ViewModelProvider.Factory> {
        error("No ViewModelProvider.Factory: the window must provide the one of the Dagger component")
    }

/** The assisted factories of the Dagger component by their class: what a view model with arguments is made from. */
val LocalAssistedFactories =
    staticCompositionLocalOf<Map<Class<*>, Provider<Any>>> {
        error("No assisted factories: the window must provide the ones of the Dagger component")
    }
