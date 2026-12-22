package com.saki.videocut.filemode.download

import java.io.File

/**
 * 下载临时数据清理（纯 Kotlin，无 Android 依赖，便于单测）。
 *
 * 只清理 filemode 自己的 `filemode_parts` 目录，不越界：
 * - 本任务（快照恢复出来的 PAUSED 任务）的 `.part` / `.part.meta.json` 保留，供严格续传；
 * - 不属于任何当前任务的 `.part` / `.part.meta.json` 直接删除（上次进程残留的孤儿数据）；
 * - `staging/` 整个清理（提交中断残留，无法续传）；
 * - `hls-<taskId>/`：无主或超过 [HLS_STALE_MS] 的 HLS 工作目录清理（filemode 自己的约定，位于 filemode_parts 内，
 *   与 media 模块使用 `bilicut/temp` 的 HLS 工作目录完全分开）；
 * - 其余未知临时文件/目录：超过 [STALE_TEMP_MS] 才清理。
 *
 * 明确不处理：`cacheDir/update`（UpdateManager.cleanupOldApks 自己清理，update 的 .part 由 update 模块负责）、
 * `bilicut/temp`（AppViewModel / media / enhance 共用临时目录）。
 */
internal object DownloadTempCleanup {

    const val STALE_TEMP_MS = 24L * 60 * 60 * 1000
    const val HLS_STALE_MS = 7L * 24 * 60 * 60 * 1000
    const val HLS_DIR_PREFIX = "hls-"
    const val PART_SUFFIX = ".part"

    fun hlsWorkDir(partDir: File, taskId: String): File = File(partDir, HLS_DIR_PREFIX + taskId)

    /** 从 `<taskId>.part` / `<taskId>.part.meta.json` 文件名反解任务 id；不是这两类文件返回 null */
    fun ownerTaskId(fileName: String): String? {
        val metaSuffix = PART_SUFFIX + ResumePolicy.META_SUFFIX
        if (fileName.endsWith(metaSuffix)) return fileName.removeSuffix(metaSuffix)
        if (fileName.endsWith(PART_SUFFIX)) return fileName.removeSuffix(PART_SUFFIX)
        return null
    }

    /**
     * 计算启动时应删除的条目（纯规划，不落盘副作用，便于单测断言）。
     * @param ownedTaskIds 快照恢复出来、仍需保留 .part 的任务 id
     */
    fun collectStale(
        root: File,
        ownedTaskIds: Set<String>,
        nowMs: Long,
        staleMs: Long = STALE_TEMP_MS,
        hlsStaleMs: Long = HLS_STALE_MS
    ): List<File> {
        if (!root.isDirectory) return emptyList()
        val children = root.listFiles() ?: return emptyList()
        val staleBefore = nowMs - staleMs
        val hlsStaleBefore = nowMs - hlsStaleMs
        val out = ArrayList<File>()
        for (child in children) {
            val name = child.name
            if (child.isDirectory) {
                when {
                    // 提交中断残留的 staging：无法续传，直接整个清掉
                    name == SaveTransaction.STAGING_DIR -> out.add(child)
                    name.startsWith(HLS_DIR_PREFIX) -> {
                        val owner = name.removePrefix(HLS_DIR_PREFIX)
                        if (owner !in ownedTaskIds || child.lastModified() < hlsStaleBefore) out.add(child)
                    }
                    child.lastModified() < staleBefore -> out.add(child)
                }
            } else {
                val owner = ownerTaskId(name)
                if (name.endsWith(ResumePolicy.META_SUFFIX + ".tmp")) {
                    // 元数据原子写的半截临时文件：主文件才是权威，直接清掉
                    out.add(child)
                } else if (owner != null) {
                    if (owner !in ownedTaskIds) out.add(child)
                } else if (child.lastModified() < staleBefore) {
                    out.add(child)
                }
            }
        }
        return out
    }

    /** 递归删除规划出的条目，返回成功删除的顶层条目数 */
    fun delete(entries: List<File>): Int {
        var removed = 0
        for (entry in entries) {
            if (!entry.exists()) continue
            val ok = runCatching { entry.deleteRecursively() }.getOrDefault(false)
            if (ok) removed++
        }
        return removed
    }
}
