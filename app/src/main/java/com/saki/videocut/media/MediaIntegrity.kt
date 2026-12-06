package com.saki.videocut.media

import java.io.File
import java.io.RandomAccessFile

/**
 * 判断本地媒体文件是否下载完整。
 *
 * 只扫描容器顶层的 box 头，不解码数据，耗时与文件大小无关；
 * 目前只认 MP4 系列（mp4 / m4v / mov / m4a），其它容器返回 UNKNOWN，不做提示。
 */
object MediaIntegrity {

    enum class State { COMPLETE, INCOMPLETE, UNKNOWN }

    private val MP4_EXT = setOf("mp4", "m4v", "mov", "m4a")
    private const val MAX_BOXES = 64

    /** 同一文件在大小与修改时间不变时只扫一次 */
    private val cache = object : LinkedHashMap<String, Boolean>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean = size > 64
    }

    fun check(file: File): State {
        if (!file.isFile) return State.UNKNOWN
        if (file.extension.lowercase() !in MP4_EXT) return State.UNKNOWN
        val key = file.absolutePath + "|" + file.length() + "|" + file.lastModified()
        synchronized(cache) { cache[key] }?.let { return if (it) State.INCOMPLETE else State.COMPLETE }
        val state = try {
            scanMp4(file)
        } catch (_: Exception) {
            State.UNKNOWN
        }
        if (state != State.UNKNOWN) {
            synchronized(cache) { cache[key] = state == State.INCOMPLETE }
        }
        return state
    }

    /** 是否需要提示「文件不完整」 */
    fun isIncomplete(file: File): Boolean = check(file) == State.INCOMPLETE

    private fun scanMp4(file: File): State {
        val len = file.length()
        if (len < 16) return State.INCOMPLETE
        RandomAccessFile(file, "r").use { raf ->
            val head = ByteArray(16)
            var pos = 0L
            var sawMoov = false
            var sawMdat = false
            var boxes = 0
            while (pos + 8 <= len) {
                raf.seek(pos)
                raf.readFully(head, 0, 8)
                var size = u32(head, 0)
                val type = String(head, 4, 4, Charsets.US_ASCII)
                var header = 8L
                if (size == 1L) {
                    if (pos + 16 > len) return State.INCOMPLETE
                    raf.readFully(head, 8, 8)
                    size = u64(head, 8)
                    header = 16L
                } else if (size == 0L) {
                    // 最后一个 box 声明「延伸到文件末尾」
                    size = len - pos
                }
                if (size < header) return State.INCOMPLETE
                // 声明的长度超出剩余字节 → 文件被截断（写成减法避免溢出）
                if (size > len - pos) return State.INCOMPLETE
                if (type == "moov") sawMoov = true
                if (type == "mdat") sawMdat = true
                if (++boxes > MAX_BOXES) return State.UNKNOWN
                pos += size
            }
            if (pos != len) return State.INCOMPLETE
            return if (sawMoov && sawMdat) State.COMPLETE else State.INCOMPLETE
        }
    }

    private fun u32(b: ByteArray, off: Int): Long =
        ((b[off].toLong() and 0xFF) shl 24) or
            ((b[off + 1].toLong() and 0xFF) shl 16) or
            ((b[off + 2].toLong() and 0xFF) shl 8) or
            (b[off + 3].toLong() and 0xFF)

    private fun u64(b: ByteArray, off: Int): Long {
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (b[off + i].toLong() and 0xFF)
        return v
    }
}
