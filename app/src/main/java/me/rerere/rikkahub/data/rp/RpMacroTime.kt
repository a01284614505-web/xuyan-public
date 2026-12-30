package me.rerere.rikkahub.data.rp

import me.rerere.ai.ui.UIMessage
import me.rerere.ai.core.MessageRole
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** Native local clock and bounded Moment-format subset. Never executes a formatter expression. */
internal object RpMacroTime {
    private val patterns = linkedMapOf(
        "YYYY" to "uuuu", "YY" to "uu", "MMMM" to "MMMM", "MMM" to "MMM", "MM" to "MM", "M" to "M",
        "DD" to "dd", "D" to "d", "dddd" to "EEEE", "ddd" to "EEE", "dd" to "EEE",
        "HH" to "HH", "H" to "H", "hh" to "hh", "h" to "h", "mm" to "mm", "m" to "m",
        "ss" to "ss", "s" to "s", "SSS" to "SSS", "A" to "a", "Z" to "XXX", "ZZ" to "xx",
    )
    private val ordered = patterns.keys.sortedByDescending { it.length }

    private fun formatMoment(value: ZonedDateTime, pattern: String): String? {
        if (pattern.length !in 1..256) return null
        if (pattern in setOf("LT", "LTS", "L", "LL", "LLL", "LLLL")) return when (pattern) {
            "LT" -> value.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
            "LTS" -> value.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.MEDIUM))
            "L" -> value.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT))
            "LL" -> value.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG))
            "LLL" -> value.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM))
            else -> value.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.LONG))
        }
        val out = StringBuilder()
        var cursor = 0
        while (cursor < pattern.length) {
            if (pattern[cursor] == '[') {
                val end = pattern.indexOf(']', cursor + 1)
                if (end < 0) return null
                out.append(pattern.substring(cursor + 1, end)); cursor = end + 1; continue
            }
            val token = ordered.firstOrNull { pattern.startsWith(it, cursor) }
            if (token == null) {
                if (pattern[cursor].isLetter()) return null // Unsupported Moment token, not a fabricated result.
                out.append(pattern[cursor]); cursor++
            } else {
                out.append(value.format(DateTimeFormatter.ofPattern(patterns.getValue(token), Locale.getDefault())))
                cursor += token.length
            }
        }
        return out.toString()
    }

    private fun duration(millis: Long): String {
        val seconds = millis.coerceAtLeast(0) / 1000
        return when {
            seconds < 60 -> "$seconds seconds"
            seconds < 3600 -> "${seconds / 60} minutes"
            seconds < 86400 -> "${seconds / 3600} hours"
            else -> "${seconds / 86400} days"
        }
    }

    private fun parseTime(raw: String, zone: ZoneId): Instant? =
        runCatching { Instant.parse(raw.trim()) }.getOrNull() ?:
        runCatching { java.time.OffsetDateTime.parse(raw.trim()).toInstant() }.getOrNull() ?:
        runCatching { LocalDateTime.parse(raw.trim().replace(' ', 'T')).atZone(zone).toInstant() }.getOrNull()

    fun resolve(command: String, args: List<String>, nowMillis: Long, history: List<UIMessage>): String? {
        val zone = ZoneId.systemDefault()
        val now = Instant.ofEpochMilli(nowMillis).atZone(zone)
        return when (command) {
            "time" -> {
                val offset = args.singleOrNull()?.trim()
                val hours = offset?.let { Regex("^UTC([+-]\\d+)$", RegexOption.IGNORE_CASE).matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }
                val value = if (hours != null && hours in -18..18) now.withZoneSameInstant(ZoneOffset.ofHours(hours)) else now
                value.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
            }
            "date" -> now.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG))
            "weekday" -> now.format(DateTimeFormatter.ofPattern("EEEE", Locale.getDefault()))
            "isotime" -> now.format(DateTimeFormatter.ofPattern("HH:mm"))
            "isodate" -> now.toLocalDate().toString()
            "datetimeformat" -> args.singleOrNull()?.let { runCatching { formatMoment(now, it) }.getOrNull() }
            "idleduration", "idle_duration" -> {
                val messages = history.filter { !it.isContextCheckpoint && (!it.isSynthetic || it.isRpOpening) }
                // ST skips the current/latest message when measuring the preceding user's idle time.
                val last = messages.dropLast(1).lastOrNull { it.role == MessageRole.USER } ?: return ""
                val then = runCatching { LocalDateTime.parse(last.createdAt.toString()).atZone(zone).toInstant() }.getOrNull()
                    ?: return ""
                duration(Duration.between(then, now.toInstant()).toMillis())
            }
            "timediff" -> {
                if (args.size != 2) return null
                val a = parseTime(args[0], zone) ?: return null
                val b = parseTime(args[1], zone) ?: return null
                duration(runCatching { kotlin.math.abs(Duration.between(a, b).toMillis()) }.getOrNull() ?: return null)
            }
            else -> null
        }
    }
}
