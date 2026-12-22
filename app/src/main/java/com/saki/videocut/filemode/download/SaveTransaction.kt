package com.saki.videocut.filemode.download

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** 已落盘成品的信息；uri 对应 MediaStore，path 对应公共/私有目录文件，二者取其一 */
internal data class SavedFile(
    val displayName: String,
    val sizeBytes: Long,
    val uri: String?,
    val path: String?
)

/**
 * 最终提交目标（生产：Android MediaStore / 公共下载目录 / 应用私有目录；单测：fake）。
 * [commit] 只能在 NonCancellable + IO 中被调用；失败时必须自行清掉半成品再抛异常。
 * [delete] 用于「提交期间到达取消」时撤回刚发布的成品（MediaStore uri 或 path）。
 */
internal interface SaveTarget {
    fun commit(staged: File, name: String, mimeType: String): SavedFile
    fun delete(saved: SavedFile)
}

/**
 * 保存阶段的两段式事务（纯 Kotlin，无 Android 依赖，便于单测）：
 *
 * 1. staging（可取消）：把 .part 复制到 cache 内的 staging 文件；期间被取消/失败则删掉 staging，
 *    **保留 .part**，下次重试/续传不受影响。
 * 2. commit（NonCancellable + IO）：把 staging 发布成最终文件（MediaStore / 目录移动）。
 *    提交一旦开始就不可中断；提交完成后才由调用方置 DONE / 写历史。
 *    若取消在提交期间到达，提交仍会完成，调用方随后用 [SavedFile] 删除成品、不写（或移除）历史。
 *
 * .part 不在这里删除：只有提交成功返回后，调用方才清理 .part 与续传元数据。
 */
internal object SaveTransaction {

    const val STAGING_DIR = "staging"
    private const val BUFFER_SIZE = 64 * 1024

    /** staging 文件放在 .part 同级的 staging 目录，文件名 = <part 文件名>.staging */
    fun stagingFileFor(part: File): File =
        File(File(part.parentFile, STAGING_DIR), part.name + ".staging")

    suspend fun save(
        part: File,
        name: String,
        mimeType: String,
        target: SaveTarget,
        staging: File = stagingFileFor(part),
        copier: suspend (File, File) -> Unit = { source, dest -> SaveTransaction.copyStaging(source, dest) },
        onCommitted: (SavedFile) -> Unit = {}
    ): SavedFile {
        if (!part.isFile || part.length() <= 0L) {
            throw IOException("part file is empty: " + part.absolutePath)
        }
        // 阶段一：staging 可取消，取消/失败只删 staging，.part 原样保留。
        // staging 完成后、提交开始前的取消检查也放在这里：同样要清掉 staging
        try {
            withContext(Dispatchers.IO) {
                copier(part, staging)
            }
            currentCoroutineContext().ensureActive()
        } catch (t: Throwable) {
            deleteQuietly(staging)
            throw t
        }
        // 阶段二：最终提交不可中断；提交期间到达的取消由调用方在提交完成后撤回成品
        return withContext(NonCancellable + Dispatchers.IO) {
            try {
                val saved = target.commit(staging, name, mimeType)
                // 先回调告知调用方「提交已落定」：即使取消在 withContext 边界生效，
                // 调用方也能凭这次回调拿到成品并决定保留（暂停→DONE）还是撤回（取消→删成品）
                onCommitted(saved)
                deleteQuietly(staging)
                saved
            } catch (t: Throwable) {
                deleteQuietly(staging)
                throw t
            }
        }
    }

    /** 把 part 完整复制到 staging；每读一块检查一次协程取消 */
    suspend fun copyStaging(source: File, dest: File, onBytes: ((Long) -> Unit)? = null) {
        val ctx = currentCoroutineContext()
        dest.parentFile?.mkdirs()
        var total = 0L
        source.inputStream().use { input ->
            dest.outputStream().use { output ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    ctx.ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    output.write(buffer, 0, read)
                    total += read
                    onBytes?.invoke(total)
                }
                output.flush()
            }
        }
        if (total <= 0L) throw IOException("staged file is empty: " + dest.absolutePath)
    }

    private fun deleteQuietly(file: File) {
        runCatching { if (file.exists()) file.delete() }
    }
}
