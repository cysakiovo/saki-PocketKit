package com.saki.videocut.media

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * HLS 分片级续传的工作目录。
 *
 * 目录约定（确定性，仅由目标文件路径决定）：
 * ```
 * <dest>.hls-work/
 *   main/                 主轨（视频，或音视频复用的单轨）
 *     manifest.txt        指纹 + 分片总数（只存 SHA-256，不落带签名的 URL 和任何请求头）
 *     init.bin             fMP4 的 EXT-X-MAP 初始化分片（有才存在）
 *     seg_000000.bin      已完整下载的分片（先写 .part 再原子改名，存在即代表完成）
 *     *.part              中断残留的临时分片，下次指纹一致时清掉
 *   audio/                独立音轨，结构与 main/ 相同（没有独立音轨就没有此目录）
 *   main.assembled.* / audio.assembled.* / final.mp4   组装/转封装中间文件
 * ```
 * 注意：这里不保存任何请求头（Cookie / Referer / Authorization 等），避免凭据落盘。
 */
object HlsWork {

    const val WORK_SUFFIX = ".hls-work"
    const val TRACK_MAIN = "main"
    const val TRACK_AUDIO = "audio"
    private const val MAGIC = "hls-work-v1"
    internal const val MANIFEST = "manifest.txt"
    internal const val INIT = "init.bin"

    /** 目标文件对应的工作目录：<dest>.hls-work */
    fun rootFor(dest: File): File = File(dest.parentFile, dest.name + WORK_SUFFIX)

    /**
     * 由 media playlist 计算指纹。输入覆盖：
     * 分片序号、分片 URL、密钥 URI、IV、初始化分片 URL；SHA-256 是确定性的。
     * 磁盘上只存摘要，不存原始带签名的 URL。
     */
    fun fingerprint(track: String, playlist: HlsMediaPlaylist): String {
        val canonical = buildString {
            append(MAGIC).append('\n')
            append("track=").append(track).append('\n')
            append("init=").append(playlist.initUrl ?: "-").append('\n')
            playlist.segments.forEachIndexed { index, seg ->
                append(index).append('|')
                append(seg.seq).append('|')
                append(seg.url).append('|')
                append(seg.keyUrl ?: "-").append('|')
                append(seg.iv?.let { bytes -> bytes.joinToString("") { hexByte(it.toInt()) } } ?: "-")
                append('\n')
            }
        }
        return sha256Hex(canonical)
    }

    /** 删除 <dest>.hls-work；下载成功后 [HlsDownloader.download] 会自动调用，取消/放弃续传时可主动调用。 */
    fun cleanup(dest: File) {
        val root = rootFor(dest)
        if (root.exists()) {
            // 清理失败不影响业务结果（可能是文件仍被占用），下次 prepare / cleanup 会重试
            root.deleteRecursively()
        }
    }

    internal fun manifestText(track: String, fingerprint: String, totalSegments: Int): String =
        "$MAGIC\ntrack=$track\nsegments=$totalSegments\nfingerprint=$fingerprint\n"

    internal fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { hexByte(it.toInt()) }
    }

    private const val HEX_DIGITS = "0123456789abcdef"

    /** 字节转两位小写十六进制（不依赖 Locale，避免格式化的本地化差异） */
    internal fun hexByte(value: Int): String {
        val v = value and 0xFF
        return "" + HEX_DIGITS[v ushr 4] + HEX_DIGITS[v and 0x0F]
    }
}

/**
 * 单条轨道（主轨或独立音轨）的分片续传状态。
 * 纯文件操作、无网络与 Android 依赖，可在 JVM 单测里直接覆盖。
 */
class HlsTrackWork(private val root: File, private val track: String) {

    /** 该轨道的状态目录（root/main 或 root/audio） */
    val dir: File = File(root, track)

    var totalSegments: Int = 0
        private set

    /**
     * 进入工作目录。
     *
     * - 指纹一致：保留已完成分片与 init，清理上次中断残留的 .part，返回 true（可续传）；
     * - 指纹不一致 / 没有有效记录：清空该轨道目录重新开始，返回 false。
     */
    fun prepare(fingerprint: String, totalSegments: Int): Boolean {
        this.totalSegments = totalSegments
        val expected = HlsWork.manifestText(track, fingerprint, totalSegments)
        val manifest = File(dir, HlsWork.MANIFEST)
        val same = manifest.isFile && runCatching { manifest.readText() }.getOrNull() == expected
        if (same) {
            dir.listFiles()?.filter { it.name.endsWith(".part") }?.forEach { it.delete() }
            touchRoot()
            return true
        }
        dir.deleteRecursively()
        if (!dir.mkdirs() && !dir.isDirectory) {
            throw IOException("无法创建 HLS 续传目录：" + dir.absolutePath)
        }
        manifest.writeText(expected)
        touchRoot()
        return false
    }

    /**
     * 刷新工作目录根的时间戳：AppViewModel 的过期清理按根目录 mtime 判断「最近是否还在尝试下载」，
     * 只写子目录里的分片不会更新根目录 mtime，所以每次续传/重试开始时补一下。
     */
    private fun touchRoot() {
        runCatching { root.setLastModified(System.currentTimeMillis()) }
    }

    /** 分片是否已完整落盘 */
    fun isCompleted(index: Int): Boolean = segmentFile(index).isFile

    /** 分片最终文件名；测试与组装都走这里，保证命名一致 */
    fun segmentFile(index: Int): File = File(dir, "seg_" + index.toString().padStart(6, '0') + ".bin")

    /** 已完成的初始化分片是否存在 */
    fun hasInit(): Boolean = File(dir, "init.bin").isFile

    fun readInit(): ByteArray = File(dir, "init.bin").readBytes()

    fun writeInit(bytes: ByteArray) {
        ensureDir()
        atomicWrite(File(dir, "init.bin"), bytes)
    }

    /**
     * 写入一个解码后的分片：先写 `seg_xxxxxx.bin.part`，完整写完后再改名为正式文件。
     * 只有改名成功的分片才会被 [isCompleted] 视为完成；中途被取消/杀掉不会留下半截正式分片。
     */
    fun writeSegment(index: Int, data: ByteArray) {
        require(totalSegments > 0 && index in 0 until totalSegments) {
            "分片序号越界：" + index + "（总分片 " + totalSegments + "）"
        }
        ensureDir()
        val target = segmentFile(index)
        val part = File(dir, target.name + ".part")
        try {
            FileOutputStream(part).use { out ->
                out.write(data)
                out.flush()
            }
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                throw IOException("分片临时文件改名失败：" + target.name)
            }
        } catch (e: Exception) {
            // 写失败时清掉临时文件，但不动之前已成功改名的分片
            part.delete()
            throw e
        }
    }

    /**
     * 按顺序拼出完整轨道文件（init 在前，分片 0..n-1）。
     * 缺少任何分片都直接抛错，不会产出「看起来完整」的坏文件。
     *
     * @param checkActive 组装是本地 IO，每拼一个分片前调用一次便于协程取消（默认空实现，方便纯 JVM 单测）
     */
    fun assemble(out: File, checkActive: () -> Unit = {}) {
        if (!dir.isDirectory) throw IOException("HLS 续传目录不存在：" + dir.absolutePath)
        out.parentFile?.mkdirs()
        try {
            FileOutputStream(out).use { sink ->
                val init = File(dir, HlsWork.INIT)
                if (init.isFile) {
                    checkActive()
                    init.inputStream().use { it.copyTo(sink) }
                }
                for (index in 0 until totalSegments) {
                    checkActive()
                    val seg = segmentFile(index)
                    if (!seg.isFile) throw IOException("HLS 续传目录缺少分片：" + index + "（" + seg.name + "）")
                    seg.inputStream().use { it.copyTo(sink) }
                }
            }
        } catch (e: Exception) {
            out.delete()
            throw e
        }
    }

    /** 清空该轨道状态 */
    fun clear() {
        dir.deleteRecursively()
    }

    private fun ensureDir() {
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
            throw IOException("无法创建 HLS 续传目录：" + dir.absolutePath)
        }
    }

    /** 先写 .part 再改名，避免留下半截的 init.bin */
    private fun atomicWrite(target: File, bytes: ByteArray) {
        val part = File(dir, target.name + ".part")
        try {
            FileOutputStream(part).use { out ->
                out.write(bytes)
                out.flush()
            }
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) throw IOException("临时文件改名失败：" + target.name)
        } catch (e: Exception) {
            part.delete()
            throw e
        }
    }
}
