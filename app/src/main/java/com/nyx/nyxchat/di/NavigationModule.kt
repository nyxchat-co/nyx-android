package com.nyx.nyxchat.di

import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.navigation.NavigationHandlerImpl
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.ActivityRetainedLifecycle
import dagger.hilt.android.components.ActivityRetainedComponent
import dagger.hilt.android.scopes.ActivityRetainedScoped
import dagger.hilt.components.SingletonComponent
import javax.inject.Qualifier

/**
 * The [NavigationHandler] of the app-wide senders: the lock, a notification tap, the global modals.
 * Their events go to every started activity ([NavigationHandlerImpl]).
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AppNavigation

@Module
@InstallIn(SingletonComponent::class)
abstract class AppNavigationModule {
    @Binds
    @AppNavigation
    abstract fun bindAppNavigationHandler(hub: NavigationHandlerImpl): NavigationHandler
}

/**
 * One [NavigationHandler] per activity, for its screens and ViewModels: what they send moves that
 * activity only, except a clear-stack event, which reaches every one ([NavigationHandlerImpl.scoped]).
 */
@Module
@InstallIn(ActivityRetainedComponent::class)
object NavigationModule {
    @Provides
    @ActivityRetainedScoped
    fun provideNavigationHandler(
        hub: NavigationHandlerImpl,
        lifecycle: ActivityRetainedLifecycle,
    ): NavigationHandler = hub.scoped().also { handler -> lifecycle.addOnClearedListener { hub.forget(handler) } }
}
