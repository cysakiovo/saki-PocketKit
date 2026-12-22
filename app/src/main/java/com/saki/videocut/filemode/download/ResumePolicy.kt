package com.saki.videocut.filemode.download

import com.google.gson.Gson
import java.io.File

/**
 * 续传元数据（纯数据，Gson 序列化到 .part 旁边的 JSON）。
 *
 * 只保存续传校验真正需要的字段：来源 URL、强 ETag / Last-Modified 校验器、已知总长。
 * 绝不保存 Referer / Cookie / Authorization / UA 等请求头，避免把敏感信息落到缓存里。
 */
internal data class ResumeMeta(
    val url: String? = null,
    /** 仅强 ETag（W/ 弱校验器不可用于 If-Range，存的时候就丢弃） */
    val etag: String? = null,
    /** Last-Modified 原文（去首尾空白） */
    val lastModified: String? = null,
    /** 已知总长；<= 0 表示未知 */
    val totalBytes: Long = 0L
)

/**
 * 严格续传判定（纯 Kotlin，无 Android 依赖，便于单测）。
 *
 * 规则：
 * - 只有 .part 旁存在校验器（强 ETag 或 Last-Modified）、URL 一致、已有字节 > 0 时才允许续传；
 *   没有任何校验器时宁可从头发，绝不带着 Range 盲续。
 * - 续传请求一定带 Range: bytes=<已有长度>-；同时带 If-Range（强 ETag 优先，其次 Last-Modified）。
 * - 只信任 206 且 Content-Range 起始偏移 == 已有长度、总长合理（end < total 或可推算）、
 *   响应校验器与保存的校验器一致；缺 Content-Range、偏移不符、总长不合理、校验器变化、200、416
 *   都按「整段重下」处理（DownloadQueue/HttpDownloader 会重置 .part 与元数据）。
 * - 取消/成功/重置后删除元数据；暂停或失败时与 .part 一起保留，供下次严格校验后续传。
 */
internal object ResumePolicy {

    const val META_SUFFIX = ".meta.json"

    private const val REASON_HTTP_200 = "http-200"
    private const val REASON_OK = "resume-ok"
    private const val REASON_RANGE_FROM_ZERO = "range-from-zero"

    private val gson = Gson()
    private val CONTENT_RANGE = Regex("""^\s*bytes\s+(\d+)-(\d+)/(\d+|\*)\s*$""", RegexOption.IGNORE_CASE)

    data class ContentRange(val start: Long, val end: Long, val total: Long?)

    sealed interface ResumePlan {
        /** 响应体能否直接写入（206 不可信时为 false：必须丢弃响应并重发无 Range 请求） */
        val useResponseBody: Boolean
        /** 是否追加到已有字节之后 */
        val append: Boolean
        /** 校验通过后的已知总长；-1 表示未知 */
        val totalBytes: Long
        val reason: String
    }

    /** 追加续传：206 校验通过，从 existingBytes 之后开始写 */
    data class Append(
        override val totalBytes: Long,
        override val reason: String = REASON_OK
    ) : ResumePlan {
        override val useResponseBody: Boolean = true
        override val append: Boolean = true
    }

    /** 整段重下：重置 .part 与元数据，从 0 开始写 */
    data class Restart(
        override val totalBytes: Long,
        override val reason: String,
        override val useResponseBody: Boolean = true
    ) : ResumePlan {
        override val append: Boolean = false
    }

    /** 206 不可信（缺 Content-Range / 偏移不符 / 校验器变化等）：丢弃响应并重发无 Range 请求 */
    data class Untrusted(override val reason: String) : ResumePlan {
        override val useResponseBody: Boolean = false
        override val append: Boolean = false
        override val totalBytes: Long = -1L
    }

    // ---------------- 校验器 ----------------

    /** 强 ETag：去掉首尾空白；弱校验器（W/ 或 w/ 开头）返回 null */
    fun strongEtag(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        if (value.startsWith("W/", ignoreCase = true)) return null
        return value
    }

    fun lastModified(raw: String?): String? = raw?.trim()?.takeIf { it.isNotEmpty() }

    /** 用来做 If-Range 的校验器：强 ETag 优先，其次 Last-Modified；都没有则 null */
    fun validatorOf(meta: ResumeMeta?): String? =
        strongEtag(meta?.etag) ?: lastModified(meta?.lastModified)

    fun hasValidator(meta: ResumeMeta?): Boolean = validatorOf(meta) != null

    /** 由响应头生成待保存的元数据；没有任何可用校验器时返回 null（不写元数据、也不允许续传） */
    fun metaFrom(url: String, etag: String?, lastModified: String?, totalBytes: Long): ResumeMeta? {
        val strong = strongEtag(etag)
        val lm = lastModified(lastModified)
        if (strong == null && lm == null) return null
        return ResumeMeta(
            url = url,
            etag = strong,
            lastModified = lm,
            totalBytes = if (totalBytes > 0L) totalBytes else 0L
        )
    }

    // ---------------- 元数据文件 ----------------

    /** .part（或 bili 下载的临时 dest）旁边的 JSON 元数据路径 */
    fun metaFileFor(dataFile: File): File = File(dataFile.parentFile, dataFile.name + META_SUFFIX)

    /** 读取元数据；文件缺失 / JSON 损坏 / 没有任何校验器时返回 null（等同于不能续传） */
    fun loadMeta(metaFile: File): ResumeMeta? {
        if (!metaFile.isFile) return null
        val raw = runCatching { gson.fromJson(metaFile.readText(Charsets.UTF_8), ResumeMeta::class.java) }
            .getOrNull() ?: return null
        val url = raw.url?.trim().orEmpty()
        if (url.isEmpty()) return null
        val meta = ResumeMeta(
            url = url,
            etag = strongEtag(raw.etag),
            lastModified = lastModified(raw.lastModified),
            totalBytes = if (raw.totalBytes > 0L) raw.totalBytes else 0L
        )
        return if (hasValidator(meta)) meta else null
    }

    /**
     * 原子写元数据（先写临时文件再改名，避免进程被杀留下半截 JSON）。
     * meta 为 null 或没有校验器时等同于删除旧元数据（重置场景）。
     * 元数据写失败不阻断下载本身：下次最多因为缺校验器而从头下载，安全优先于续传。
     */
    fun saveMeta(metaFile: File, meta: ResumeMeta?): Boolean {
        if (meta == null || !hasValidator(meta)) {
            deleteMeta(metaFile)
            return false
        }
        return runCatching {
            val parent = metaFile.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            val tmp = File(metaFile.parentFile, metaFile.name + ".tmp")
            val json = gson.toJson(meta)
            tmp.writeText(json, Charsets.UTF_8)
            if (!tmp.renameTo(metaFile)) {
                metaFile.writeText(json, Charsets.UTF_8)
                tmp.delete()
            }
            true
        }.getOrDefault(false)
    }

    fun saveMetaFrom(
        metaFile: File,
        url: String,
        etag: String?,
        lastModified: String?,
        totalBytes: Long
    ): Boolean = saveMeta(metaFile, metaFrom(url, etag, lastModified, totalBytes))

    fun deleteMeta(metaFile: File) {
        runCatching { if (metaFile.exists()) metaFile.delete() }
        runCatching { File(metaFile.parentFile, metaFile.name + ".tmp").delete() }
    }

    // ---------------- 续传判定 ----------------

    /** 是否可以带 Range / If-Range 续传 */
    fun canResume(url: String, existingBytes: Long, meta: ResumeMeta?): Boolean {
        if (existingBytes <= 0L) return false
        if (meta == null || !hasValidator(meta)) return false
        if (meta.url != url) return false
        // 已有字节比记录的总长还大：.part 与元数据对不上，按失效处理，从头下
        if (meta.totalBytes > 0L && existingBytes > meta.totalBytes) return false
        return true
    }

    /** 续传请求头：没有校验器时不发 Range（从头下），绝不裸续 */
    fun resumeHeaders(existingBytes: Long, meta: ResumeMeta?): Map<String, String> {
        val validator = validatorOf(meta)
        if (existingBytes <= 0L || validator == null) return emptyMap()
        val headers = LinkedHashMap<String, String>()
        headers["Range"] = "bytes=$existingBytes-"
        headers["If-Range"] = validator
        return headers
    }

    /** 响应的校验器是否与保存的一致（只认 If-Range 用到的那个校验器，缺失/弱 ETag 都算不一致） */
    fun validatorMatches(saved: ResumeMeta, etag: String?, lastModified: String?): Boolean {
        val savedEtag = strongEtag(saved.etag)
        val respEtag = strongEtag(etag)
        val savedLm = lastModified(saved.lastModified)
        val respLm = lastModified(lastModified)
        if (savedEtag != null) {
            if (respEtag != savedEtag) return false
            // 保存时同时记了 Last-Modified 且响应也带了：两者都要一致
            if (savedLm != null && respLm != null && respLm != savedLm) return false
            return true
        }
        if (savedLm != null) return respLm == savedLm
        return false
    }

    /** 解析 Content-Range: bytes start-end/total（total 可为 *）；格式不合法返回 null */
    fun parseContentRange(header: String?): ContentRange? {
        if (header.isNullOrBlank()) return null
        val match = CONTENT_RANGE.find(header) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val totalRaw = match.groupValues[3]
        val total: Long? = if (totalRaw == "*") null else (totalRaw.toLongOrNull() ?: return null)
        if (end < start) return null
        return ContentRange(start, end, total)
    }

    /**
     * 根据响应决定怎么写。200 一定整段重下；206 必须通过偏移 / 总长 / 校验器 / Content-Length 四重校验。
     *
     * @param existingBytes 发请求时 .part 已有长度（没发 Range 时也传实际长度，用于判断是否重置）
     * @param sentRange 这次请求是否带了 Range（即 canResume 为 true）
     * @param contentLength 响应体长度；-1 表示未知（chunked 等）
     * @param savedMeta 发请求时保存的元数据（sentRange 为 true 时必填）
     */
    fun planResponse(
        url: String,
        existingBytes: Long,
        sentRange: Boolean,
        code: Int,
        etag: String?,
        lastModified: String?,
        contentRange: String?,
        contentLength: Long,
        savedMeta: ResumeMeta?
    ): ResumePlan {
        if (code == 200) {
            val total = if (contentLength > 0L) contentLength else -1L
            return Restart(total, REASON_HTTP_200, useResponseBody = true)
        }
        if (code != 206) return Untrusted("unexpected-code")

        val range = parseContentRange(contentRange) ?: return Untrusted("missing-content-range")
        val expectedStart = if (sentRange) existingBytes else 0L
        if (range.start != expectedStart) return Untrusted("start-offset-mismatch")
        if (contentLength >= 0L && range.end - range.start + 1L != contentLength) {
            return Untrusted("content-length-mismatch")
        }
        val total: Long = when {
            range.total != null -> {
                if (range.total <= range.end) return Untrusted("total-too-small")
                range.total
            }
            // 续传时总长未知（bytes start-end/*）无法证明这段响应一直到文件末尾，
            // 不能把半截当完整文件；宁可整段重下也不冒截断风险
            sentRange -> return Untrusted("unknown-total")
            // 没请求 Range 却回了 206：从 0 开始且 Content-Length 已知时，总长就是本次完整长度
            contentLength >= 0L -> range.end + 1L
            else -> return Untrusted("unknown-total")
        }

        if (!sentRange) {
            // 没请求 Range 却回了 206：只有从 0 开始、长度自洽才当整段数据用
            return Restart(if (total > 0L) total else -1L, REASON_RANGE_FROM_ZERO, useResponseBody = true)
        }
        val saved = savedMeta ?: return Untrusted("missing-saved-meta")
        if (saved.url != url) return Untrusted("url-mismatch")
        if (!hasValidator(saved)) return Untrusted("missing-validator")
        if (!validatorMatches(saved, etag, lastModified)) return Untrusted("validator-changed")
        return Append(total)
    }
}
