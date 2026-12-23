package com.saki.videocut.live.m3u

import java.net.URI

/**
 * M3U / M3U8 订阅解析（纯 Kotlin，无 Android 依赖）。
 *
 * 支持：
 * - `#EXTINF:-1 tvg-logo="..." group-title="..." http-user-agent="..." http-referrer="...",频道名`
 * - `#EXTGRP:分组`、`#EXTVLCOPT:http-user-agent=...` / `http-referrer=...`
 * - URL 上的 `|User-Agent=...&Referer=...` 后缀（会剥离后再作为播放头）
 * - CRLF / BOM / 注释行 / 空行
 *
 * 明确拒绝 HLS 媒体清单（`#EXT-X-TARGETDURATION` / `#EXT-X-STREAM-INF` 等），避免把分片地址当频道。
 */
object M3uParser {

    private val ATTR_RE = Regex("""([A-Za-z0-9_-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s,]+))""")

    fun parse(
        text: String,
        defaultUserAgent: String? = null,
        defaultReferer: String? = null
    ): List<M3uChannel> {
        val body = text.removePrefix("\uFEFF")
        if (body.isBlank()) throw M3uParseException(M3uParseException.Kind.EMPTY)
        if (body.contains("#EXT-X-TARGETDURATION") ||
            body.contains("#EXT-X-STREAM-INF") ||
            body.contains("#EXT-X-MEDIA-SEQUENCE")
        ) {
            throw M3uParseException(M3uParseException.Kind.HLS_MEDIA_PLAYLIST)
        }

        val out = ArrayList<M3uChannel>()
        val seenUrls = HashSet<String>()
        var pendingName: String? = null
        var pendingGroup: String? = null
        var pendingLogo: String? = null
        var pendingUa: String? = null
        var pendingReferer: String? = null
        var pendingExtGrp: String? = null

        fun resetPending() {
            pendingName = null
            pendingGroup = null
            pendingLogo = null
            pendingUa = null
            pendingReferer = null
            pendingExtGrp = null
        }

        for (rawLine in body.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    val payload = line.substringAfter(':')
                    val comma = findNameComma(payload)
                    val attrPart = if (comma >= 0) payload.substring(0, comma) else payload
                    val title = if (comma >= 0) payload.substring(comma + 1).trim() else ""
                    val attrs = parseAttrs(attrPart)
                    pendingName = title.ifBlank { attrs["tvg-name"].orEmpty().trim() }.takeIf { it.isNotBlank() }
                    pendingGroup = attrs["group-title"]?.trim()?.takeIf { it.isNotBlank() }
                    pendingLogo = (attrs["tvg-logo"] ?: attrs["logo"])?.trim()?.takeIf { it.isNotBlank() }
                    pendingUa = (attrs["http-user-agent"] ?: attrs["user-agent"])?.trim()?.takeIf { it.isNotBlank() }
                    pendingReferer = (attrs["http-referrer"] ?: attrs["http-referer"] ?: attrs["referer"])
                        ?.trim()?.takeIf { it.isNotBlank() }
                }

                line.startsWith("#EXTGRP:", ignoreCase = true) -> {
                    pendingExtGrp = line.substringAfter(':').trim().takeIf { it.isNotBlank() }
                }

                line.startsWith("#EXTVLCOPT:", ignoreCase = true) -> {
                    val opt = line.substringAfter(':').trim()
                    val idx = opt.indexOf('=')
                    if (idx > 0) {
                        val key = opt.substring(0, idx).trim().lowercase()
                        val value = opt.substring(idx + 1).trim().trim('"', '\'')
                        if (value.isNotEmpty()) {
                            when (key) {
                                "http-user-agent", "user-agent" -> pendingUa = value
                                "http-referrer", "http-referer", "referer" -> pendingReferer = value
                            }
                        }
                    }
                }

                line.startsWith("#") -> Unit

                line.startsWith("http://", ignoreCase = true) || line.startsWith("https://", ignoreCase = true) -> {
                    val parsed = splitUrlHeaders(line)
                    val url = parsed.first
                    if (url.isNotEmpty() && seenUrls.add(url)) {
                        val attrs = parsed.second
                        val group = (pendingGroup ?: pendingExtGrp.orEmpty()).trim()
                        val name = pendingName?.takeIf { it.isNotBlank() }
                            ?: hostOf(url).ifBlank { "频道 ${out.size + 1}" }
                        out += M3uChannel(
                            name = name,
                            url = url,
                            group = group,
                            logo = pendingLogo,
                            userAgent = pendingUa ?: attrs["user-agent"] ?: defaultUserAgent?.trim()?.takeIf { it.isNotBlank() },
                            referer = pendingReferer ?: attrs["referer"] ?: defaultReferer?.trim()?.takeIf { it.isNotBlank() }
                        )
                    }
                    resetPending()
                }

                // 非 http(s) 的裸行（rtmp / 相对路径 / 注释残片）直接忽略
                else -> Unit
            }
        }
        if (out.isEmpty()) throw M3uParseException(M3uParseException.Kind.NO_CHANNEL)
        return out
    }

    /** 找到 EXTINF 属性段之后、频道名之前的逗号（忽略引号内的逗号）。 */
    private fun findNameComma(payload: String): Int {
        var quote: Char? = null
        for (i in payload.indices) {
            val c = payload[i]
            if (quote != null) {
                if (c == quote) quote = null
            } else if (c == '"' || c == '\'') {
                quote = c
            } else if (c == ',') {
                return i
            }
        }
        return -1
    }

    private fun parseAttrs(attrPart: String): Map<String, String> {
        val result = HashMap<String, String>()
        for (m in ATTR_RE.findAll(attrPart)) {
            val key = m.groupValues[1].lowercase()
            val value = m.groupValues[2].ifEmpty { m.groupValues[3] }.ifEmpty { m.groupValues[4] }
            if (value.isNotEmpty() && key !in result) result[key] = value
        }
        return result
    }

    /** 处理 `http://x/y.m3u8|User-Agent=xx&Referer=yy` 这种内联头。 */
    private fun splitUrlHeaders(raw: String): Pair<String, Map<String, String>> {
        val sep = raw.indexOf('|')
        if (sep < 0) return raw to emptyMap()
        val url = raw.substring(0, sep).trim()
        val headers = HashMap<String, String>()
        for (piece in raw.substring(sep + 1).split('&')) {
            val idx = piece.indexOf('=')
            if (idx <= 0) continue
            val key = piece.substring(0, idx).trim().lowercase()
            val value = piece.substring(idx + 1).trim()
            if (value.isEmpty()) continue
            when (key) {
                "user-agent", "http-user-agent" -> headers["user-agent"] = value
                "referer", "referrer", "http-referrer", "http-referer" -> headers["referer"] = value
            }
        }
        return url to headers
    }

    private fun hostOf(url: String): String =
        runCatching { URI(url).host?.removePrefix("www.").orEmpty() }.getOrDefault("")
}
