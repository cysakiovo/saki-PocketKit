package com.saki.videocut.util

import java.io.File

/** 缓存目录统计 / 清理（纯文件操作，JVM 单测可跑） */
object CacheCleaner {
    /** 目录占用字节数；不存在或不是目录算 0 */
    fun dirSize(dir: File): Long {
        if (!dir.isDirectory) return 0L
        var total = 0L
        dir.walkTopDown().forEach { f -> if (f.isFile) total += f.length() }
        return total
    }

    /** 删掉目录里的全部内容，返回真正释放的字节数；目录本身保留 */
    fun deleteContents(dir: File): Long {
        if (!dir.isDirectory) return 0L
        var freed = 0L
        dir.walkBottomUp().forEach { f ->
            if (f.isFile) {
                val len = f.length()
                if (f.delete()) freed += len
            } else if (f != dir && f.isDirectory) {
                f.delete()
            }
        }
        return freed
    }
}
