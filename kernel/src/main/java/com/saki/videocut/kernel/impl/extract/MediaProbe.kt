package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.*
import android.media.MediaMetadataRetriever
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 远程媒体时长探测。
 *
 * 用途：网页里内联的时长字段单位极不统一（秒 / 毫秒混用，字段名也不写单位），
 * 只靠字段名猜单位会把 8 秒的短视频显示成 2:13:20。这里直接问媒体本身要时长，
 * 拿到就以它为准，探测失败（不支持 Range、加密、超时）返回 0，调用方回退到字段启发式。
 *
 * 只读元数据，不会把整个文件拉下来；超过 timeoutMs 就不等结果了（后台线程自己收尾）。
 */
object MediaProbe {

    suspend fun durationSec(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Long = 8000L
    ): Int = withTimeoutOrNull(timeoutMs) {
        withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(url, headers)
                val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
                (ms / 1000L).toInt()
            } catch (e: Exception) {
                0
            } finally {
                runCatching { retriever.release() }
            }
        }
    } ?: 0
}
