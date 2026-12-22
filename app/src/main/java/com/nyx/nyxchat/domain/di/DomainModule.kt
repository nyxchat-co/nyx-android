package com.nyx.nyxchat.domain.di

import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Domain module for dependency injection
 * Use cases are automatically available through constructor injection
 * since they use @Inject constructors
 */
@Module
@InstallIn(SingletonComponent::class)
object DomainModule {
    // Use cases with @Inject constructors don't need explicit @Provides methods
    // ViewModels use viewModelScope by default (can be overridden in tests)
}
