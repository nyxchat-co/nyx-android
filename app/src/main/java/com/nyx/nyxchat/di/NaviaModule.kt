package com.nyx.nyxchat.di

import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.repository.NaviaRepositoryImpl
import com.nyx.nyxchat.domain.repository.NaviaRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Dagger Hilt module for Navia dependency injection.
 *
 * This module provides bindings for Navia-related components:
 * - [NaviaRepository] interface bound to [NaviaRepositoryImpl]
 * - [NaviaManager] is automatically provided via @Inject constructor
 *
 * All components are scoped as Singleton to ensure single instances
 * throughout the application lifecycle.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class NaviaModule {
    /**
     * Binds the [NaviaRepositoryImpl] implementation to the [NaviaRepository] interface.
     *
     * This allows the repository to be injected anywhere the interface is required,
     * following the dependency inversion principle.
     *
     * @param naviaRepositoryImpl The concrete implementation
     * @return The repository interface
     */
    @Binds
    @Singleton
    abstract fun bindNaviaRepository(naviaRepositoryImpl: NaviaRepositoryImpl): NaviaRepository
}
