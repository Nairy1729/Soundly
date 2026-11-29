package com.soundly.audiostickers

import java.net.URI
import java.util.Locale

fun validTrim(start: Long, end: Long, duration: Long) = start >= 0 && end > start && end <= duration
fun timeLabel(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
fun sourceLink(text: String): String? = Regex("""https?://[^\s<>]+""", RegexOption.IGNORE_CASE)
    .findAll(text.take(8192)).map { it.value.trimEnd('.', ',', ')', ']') }
    .firstOrNull { value ->
        runCatching { URI(value).let { it.host?.contains('.') == true && it.userInfo == null } }.getOrDefault(false)
    }
fun sourceName(url: String): String {
    val host = URI(url).host.lowercase(Locale.ROOT)
    return if (host == "instagram.com" || host.endsWith(".instagram.com")) "Instagram" else host
}
fun matchesSound(query: String, vararg fields: String) = query.trim().split(Regex("\\s+")).all { token ->
    fields.any { it.contains(token, ignoreCase = true) }
}
fun safeAudioName(name: String) = Regex("[a-f0-9-]{36}\\.m4a").matches(name)

