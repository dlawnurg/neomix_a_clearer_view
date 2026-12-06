package com.neomix.ai.glasses.util

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LogCategory {
    BLE,
    OPUS,
    AUDIO,
    AI,
    WIFI,
    SYS
}

enum class LogLevel {
    INFO,
    WARN,
    ERROR
}

data class DebugLogEntry(
    val id: Long,
    val timestamp: String,
    val category: LogCategory,
    val level: LogLevel,
    val message: String
) {
    fun formatLine(): String = "[$timestamp] [${category.name}/${level.name}] $message"
}

object DebugLogger {
    private const val MAX_ENTRIES = 600
    private val REDACT_RULES = listOf(
        Regex("""AIza[0-9A-Za-z_-]{10,}""") to "AIza***",
        Regex("""sk-[A-Za-z0-9_-]{10,}""") to "sk-***",
        Regex("""(?i)(Bearer\s+)[A-Za-z0-9._-]{8,}""") to "$1***",
        Regex("""(?i)([?&]key=)[^&\s]+""") to "$1***",
        Regex("""(?i)(password|passphrase|pwd|pass)\s*[=:]\s*[^\s,;)]+""") to "$1=***"
    )
    private val timeFormat = ThreadLocal.withInitial {
        SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    }
    private var nextId = 1L

    private val _entries = MutableStateFlow<List<DebugLogEntry>>(emptyList())
    val entries: StateFlow<List<DebugLogEntry>> = _entries.asStateFlow()

    /** Masks API keys and bearer tokens before log lines are persisted or exported. */
    fun redact(text: String): String {
        var out = text
        for ((pattern, replacement) in REDACT_RULES) {
            out = pattern.replace(out, replacement)
        }
        return out
    }

    fun i(category: LogCategory, message: String) = add(category, LogLevel.INFO, message)
    fun w(category: LogCategory, message: String) = add(category, LogLevel.WARN, message)
    fun e(category: LogCategory, message: String, throwable: Throwable? = null) {
        val full = if (throwable != null) {
            "$message (${throwable.javaClass.simpleName}: ${throwable.message})"
        } else {
            message
        }
        add(category, LogLevel.ERROR, full)
    }

    @Synchronized
    private fun add(category: LogCategory, level: LogLevel, message: String) {
        val safeMessage = redact(message)
        val ts = timeFormat.get()?.format(Date()) ?: ""
        val entry = DebugLogEntry(
            id = nextId++,
            timestamp = ts,
            category = category,
            level = level,
            message = safeMessage
        )
        runCatching {
            when (level) {
                LogLevel.INFO -> Log.i("NeoMix/${category.name}", safeMessage)
                LogLevel.WARN -> Log.w("NeoMix/${category.name}", safeMessage)
                LogLevel.ERROR -> Log.e("NeoMix/${category.name}", safeMessage)
            }
        }
        _entries.update { current ->
            (current + entry).takeLast(MAX_ENTRIES)
        }
    }

    fun clear() {
        _entries.value = emptyList()
    }

    fun exportText(filter: LogCategory? = null, onlyErrorsAndWarnings: Boolean = false): String {
        val list = _entries.value.filter { entry ->
            val matchesCat = filter == null || entry.category == filter
            val matchesLevel = !onlyErrorsAndWarnings || entry.level == LogLevel.ERROR || entry.level == LogLevel.WARN
            matchesCat && matchesLevel
        }
        return list.joinToString("\n") { it.formatLine() }
    }
}
