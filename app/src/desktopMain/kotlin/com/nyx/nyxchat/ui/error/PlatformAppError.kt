package com.nyx.nyxchat.ui.error

import androidx.sqlite.SQLiteException
import com.nyx.nyxchat.domain.model.AppError

internal fun platformAppError(error: Throwable): AppError? = when (error) {
    is SQLiteException ->
        AppError.DatabaseError(
            message = "Database error occurred",
            cause = error,
        )

    else -> null
}
