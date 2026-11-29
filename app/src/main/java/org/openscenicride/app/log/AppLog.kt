// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.log

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * In-memory debug log that the user can share from the Log tab. It keeps the most recent
 * lines only, and mirrors everything to logcat.
 */
object AppLog {
    private const val MAX_LINES = 8000
    private val lines = ArrayDeque<String>(MAX_LINES)
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private val _revision = MutableStateFlow(0L)
    /** Increases whenever the log changes, so the UI knows when to refresh. */
    val revision: StateFlow<Long> = _revision.asStateFlow()

    fun d(tag: String, message: String) = add('D', tag, message)

    fun w(tag: String, message: String) = add('W', tag, message)

    fun e(tag: String, message: String, error: Throwable? = null) =
        add('E', tag, if (error == null) message else "$message (${error::class.java.simpleName}: ${error.message})")

    @Synchronized
    private fun add(level: Char, tag: String, message: String) {
        if (lines.size >= MAX_LINES) lines.removeFirst()
        lines.addLast("${timeFormat.format(Date())} $level/$tag: $message")
        _revision.value = _revision.value + 1
        when (level) {
            'E' -> Log.e(tag, message)
            'W' -> Log.w(tag, message)
            else -> Log.d(tag, message)
        }
    }

    @Synchronized
    fun snapshot(): List<String> = lines.toList()

    @Synchronized
    fun tail(count: Int): List<String> = lines.toList().takeLast(count)

    @Synchronized
    fun clear() {
        lines.clear()
        _revision.value = _revision.value + 1
    }
}
