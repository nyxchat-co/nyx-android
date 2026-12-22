package com.nyx.nyxchat.ui.modal

import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
interface GlobalModalManagerProvider {
    fun globalModalManager(): GlobalModalManager
}
