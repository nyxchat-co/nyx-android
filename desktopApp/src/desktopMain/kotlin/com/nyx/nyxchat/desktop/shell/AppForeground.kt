package com.nyx.nyxchat.desktop.shell

import com.nyx.nyxchat.domain.message.AppVisibility
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import javax.inject.Inject

/**
 * A running desktop app is never in the background: it stays connected whether or not its window has the focus, so it is always
 * visible and never stops. Only a return of the focus is announced.
 */
class AppForeground @Inject constructor(private val focus: WindowFocus) : AppVisibility {
    override fun isVisible(): Boolean = true

    override val starts: Flow<Unit> = focus.changes.filter { it }.map { }

    override val stops: Flow<Unit> = emptyFlow()
}
