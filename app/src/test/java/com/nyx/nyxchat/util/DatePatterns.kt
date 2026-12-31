package com.nyx.nyxchat.util

import android.text.format.DateFormat
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import java.util.Locale

/** Runs [block], which builds chat rows, with one date pattern in place of the system's, which a plain JVM test does not have. */
internal fun <T> withDatePattern(block: () -> T): T = mockStatic(DateFormat::class.java).use { format ->
    format.`when`<String> { DateFormat.getBestDateTimePattern(any<Locale>(), any()) }.thenReturn("d MMM y")
    block()
}
