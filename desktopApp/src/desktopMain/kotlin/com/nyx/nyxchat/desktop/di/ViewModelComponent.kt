package com.nyx.nyxchat.desktop.di

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import dagger.BindsInstance
import dagger.Subcomponent
import javax.inject.Provider

@Subcomponent(modules = [ViewModelModule::class])
interface ViewModelComponent {
    val viewModels: Map<Class<*>, @JvmSuppressWildcards Provider<ViewModel>>

    val assistedFactories: Map<Class<*>, @JvmSuppressWildcards Provider<Any>>

    @Subcomponent.Factory
    interface Factory {
        fun create(@BindsInstance savedStateHandle: SavedStateHandle): ViewModelComponent
    }
}
