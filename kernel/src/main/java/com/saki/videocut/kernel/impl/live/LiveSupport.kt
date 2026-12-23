package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonObject
import java.net.URLEncoder
import kotlinx.coroutines.CancellationException

/**
 * 三个现有直播平台共用的纯函数小工具（从 App 侧 LiveCatalog / LiveSearchApi 迁入）。
 * 不引用 Android 资源，便于 kernel 热更新与离线单测。
 */

internal val EM_TAG_RE = Regex("<[^>]+>")

internal fun encodeUrl(value: String): String =
    runCatching { URLEncoder.encode(value, "UTF-8") }.getOrDefault(value)

internal fun unescapeHtml(value: String): String = value
    .replace("&quot;", "\"")
    .replace("&#39;", "'")
    .replace("&apos;", "'")
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .replace("&nbsp;", " ")
    .replace("&amp;", "&")

internal fun stripTags(value: String): String =
    unescapeHtml(EM_TAG_RE.replace(value, "")).trim()

/** 协议相对 / http 的图片统一升成 https，RemoteImage 只吃 https。 */
internal fun secureUrl(raw: String): String? {
    val value = raw.trim()
    return when {
        value.isEmpty() -> null
        value.startsWith("//") -> "https:" + value
        value.startsWith("http://") -> "https://" + value.removePrefix("http://")
        value.startsWith("https://") -> value
        else -> null
    }
}

internal fun String.toSecureUrl(): String =
    if (startsWith("http://")) "https://" + removePrefix("http://") else this

/** 17.7万 / 1.2亿 / 3288 这种中文计数。 */
internal fun parseCnNumber(raw: String): Long? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    val unit = when {
        text.endsWith("亿") -> 100000000L
        text.endsWith("万") -> 10000L
        else -> 1L
    }
    val number = text.removeSuffix("亿").removeSuffix("万").trim()
    val value = number.toDoubleOrNull() ?: return null
    return (value * unit).toLong()
}

/**
 * 从 HTML 里按标记位置抠一段括号平衡的 JSON 数组。
 * 斗鱼 /directory/all 里的 cateList 没有独立接口，只能这样取。
 */
internal fun extractJsonArray(text: String, marker: String): String? {
    val start = text.indexOf(marker)
    if (start < 0) return null
    val open = text.indexOf('[', start + marker.length)
    if (open < 0) return null
    var depth = 0
    var inString = false
    var escaped = false
    var index = open
    while (index < text.length) {
        val ch = text[index]
        if (escaped) {
            escaped = false
        } else if (inString && ch == '\\') {
            escaped = true
        } else if (ch == '"') {
            inString = !inString
        } else if (!inString && ch == '[') {
            depth += 1
        } else if (!inString && ch == ']') {
            depth -= 1
            if (depth == 0) return text.substring(open, index + 1)
        }
        index += 1
    }
    return null
}

/** Gson 的 JsonPrimitive 对数字调 asString 也能拿到文本。 */
internal fun JsonObject?.stringOrEmpty(name: String): String {
    val element = this?.get(name) ?: return ""
    if (!element.isJsonPrimitive) return ""
    return runCatching { element.asString }.getOrDefault("")
}

internal fun <T> extract(block: () -> T): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    null
}
