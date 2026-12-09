// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 saki-LinkDeck contributors
package com.saki.videocut.photo.core

/**
 * 批量重命名纯函数。
 *
 * 只处理字符串与列表，不读写文件系统，也不依赖任何 `android.*`，
 * 因此可以直接在 JVM 单测里跑。调用方拿到名字后再自己落盘。
 *
 * 典型组合：`BatchRename.sanitize(BatchRename.apply(pattern, i, start, name, today))`，
 * 整批算完再交给 [dedupe] 去重。
 */
object BatchRename {

    /** 默认文件名长度上限（按字符数计，不按字节数）。 */
    const val DEFAULT_MAX_LENGTH: Int = 120

    /** Windows / FAT32 不允许出现在文件名里的字符。 */
    private const val ILLEGAL_CHARS: String = "/\\:*?\"<>|"

    /** 占位符：{name}、{n}、{n:3}、{date}、{ext}。未知占位符原样保留。 */
    private val PLACEHOLDER: Regex = Regex("""\{([A-Za-z]+)(?::(\d{1,2}))?}""")

    /** 去重时最多尝试的后缀序号，防止异常输入把循环拖死。 */
    private const val MAX_DEDUPE_ATTEMPTS: Int = 9999

    /**
     * 按模板生成新文件名。
     *
     * 支持的占位符：
     * - `{name}` 原名（不含扩展名）
     * - `{n}` 序号（= [startAt] + [index]）
     * - `{n:3}` 补零到 3 位的序号，宽度允许 1..12
     * - `{date}` 当天日期，调用方传入 `yyyyMMdd` 形式的字符串
     * - `{ext}` 原扩展名（不含点）；原名没有扩展名时为空串
     *
     * 扩展名会自动保留：模板里没写 `{ext}`、结果也不以原扩展名结尾时，
     * 会自动补上 `.` + 原扩展名，避免出现没有后缀的文件。
     *
     * @param pattern 模板；空白模板视为"不改名"，直接返回 [originalName]
     * @param index 本批内的下标（从 0 开始）
     * @param startAt 序号起点，最终序号 = startAt + index
     * @param originalName 原名，可含扩展名
     * @param dateYmd 日期字符串，由调用方按 `yyyyMMdd` 生成
     * @return 新文件名（未做非法字符过滤，需再调 [sanitize]）
     */
    fun apply(
        pattern: String,
        index: Int,
        startAt: Int,
        originalName: String,
        dateYmd: String,
    ): String {
        if (pattern.isBlank()) return originalName

        val (base, ext) = splitExtension(originalName)
        val seq = startAt.toLong().plus(index.toLong()).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()

        val replaced = PLACEHOLDER.replace(pattern) { match ->
            val key = match.groupValues[1]
            val width = match.groupValues[2]
            when (key) {
                "name" -> base
                "date" -> dateYmd
                "ext" -> ext
                "n" -> if (width.isEmpty()) seq.toString() else seq.toString().padStart(width.toInt().coerceIn(1, 12), '0')
                else -> match.value
            }
        }

        val withExt = appendExtensionIfMissing(replaced, ext)
        return if (withExt.isBlank()) originalName else withExt
    }

    /**
     * 同批重名时追加 `-1`、`-2`……，返回与输入等长的列表。
     *
     * 后缀插在扩展名之前；比较时忽略大小写（FAT32 / exFAT 分区不区分大小写），
     * 但输出保留调用方给的原始大小写。已被占用的候选名会跳过，
     * 例如 `[a.jpg, a-1.jpg, a.jpg]` 的第三个会得到 `a-2.jpg`。
     */
    fun dedupe(names: List<String>): List<String> {
        if (names.isEmpty()) return emptyList()
        val used = HashSet<String>(names.size * 2)
        val result = ArrayList<String>(names.size)

        for (name in names) {
            if (used.add(name.lowercase())) {
                result.add(name)
                continue
            }

            val (base, ext) = splitExtension(name)
            var candidate = name
            var attempt = 1
            while (attempt <= MAX_DEDUPE_ATTEMPTS) {
                candidate = if (ext.isEmpty()) "$base-$attempt" else "$base-$attempt.$ext"
                if (used.add(candidate.lowercase())) break
                attempt++
            }
            // 极端情况（同名条目超过 9999 个）兜底，保证不返回重名
            if (attempt > MAX_DEDUPE_ATTEMPTS) {
                candidate = "$candidate-dup"
                used.add(candidate.lowercase())
            }
            result.add(candidate)
        }
        return result
    }

    /**
     * 过滤非法字符并限长。
     *
     * `/ \ : * ? " < > |` 与控制字符（0x00-0x1F、0x7F）统一替换成 `_`；
     * 首尾空白、结尾的点会被去掉（部分文件系统不接受以点结尾）。
     * 超长时截断**文件名主体**、保留扩展名，最终长度不超过 [maxLength]。
     *
     * @param maxLength 整个文件名的字符数上限，小于 1 时按 1 处理
     */
    fun sanitize(name: String, maxLength: Int = DEFAULT_MAX_LENGTH): String {
        val limit = maxLength.coerceAtLeast(1)
        val builder = StringBuilder(name.length)
        for (ch in name) {
            val illegal = ch.isISOControl() || ch in ILLEGAL_CHARS
            builder.append(if (illegal) '_' else ch)
        }

        var cleaned = builder.toString().trim().trimEnd('.')
        if (cleaned.isEmpty()) cleaned = "_"
        return truncateKeepingExtension(cleaned, limit)
    }

    /** 拆出"主体 + 扩展名"；`.hidden`、`photo.` 这类都按无扩展名处理。 */
    private fun splitExtension(name: String): Pair<String, String> {
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.length - 1) return name to ""
        return name.substring(0, dot) to name.substring(dot + 1)
    }

    /** 模板没写 {ext} 时补上扩展名；结果已以该扩展名结尾就不重复追加。 */
    private fun appendExtensionIfMissing(name: String, ext: String): String {
        if (ext.isEmpty()) return name
        val suffix = ".$ext"
        return if (name.endsWith(suffix, ignoreCase = true)) name else name + suffix
    }

    /** 截断主体、保留扩展名；扩展名本身装不下时退化为直接截断。 */
    private fun truncateKeepingExtension(name: String, maxLength: Int): String {
        if (name.length <= maxLength) return name
        val (base, ext) = splitExtension(name)
        if (ext.isEmpty()) return name.take(maxLength)
        val suffix = ".$ext"
        if (suffix.length >= maxLength) return name.take(maxLength)
        return base.take(maxLength - suffix.length) + suffix
    }
}
