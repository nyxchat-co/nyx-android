package com.nyx.nyxchat.desktop.di

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import kotlin.reflect.KClass

class ComponentViewModelFactory(private val components: ViewModelComponent.Factory) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: KClass<T>, extras: CreationExtras): T {
        val provider = components.create(extras.createSavedStateHandle()).viewModels[modelClass.java]
        checkNotNull(provider) { "${modelClass.simpleName} is not in the view model map" }
        return modelClass.java.cast(provider.get())!!
    }
}
