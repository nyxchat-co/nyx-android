package com.nyx.nyxchat.di

import javax.inject.Qualifier

/** The coroutine scope of the mediator socket and what runs with it. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class WebSocketScope
