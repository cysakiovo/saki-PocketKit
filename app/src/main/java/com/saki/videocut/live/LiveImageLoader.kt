package com.saki.videocut.live

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.saki.videocut.extract.ExtractHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * 直播广场的远程图片加载（仓库里没有 Coil，这里自己实现一个小的）。
 *
 * 设计要点：
 * - 复用 [ExtractHttp.client]（同一套超时 / 连接池），只额外补图片接口需要的 UA 与 Referer；
 * - 先按 inJustDecodeBounds 读尺寸，再按 inSampleSize 降采样解码，封面一律 RGB_565（省一半内存）；
 * - LruCache 按字节数计（上限 20MB），列表滚回来时命中缓存，不会反复重解码；
 * - 加载失败只是返回 null，UI 显示占位底色，不抛不崩。
 */
object LiveImageLoader {

    private const val CACHE_BYTES = 20 * 1024 * 1024
    private const val MAX_BYTES_PER_IMAGE = 8 * 1024 * 1024

    private val cache = object : LruCache<String, Bitmap>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    suspend fun load(
        url: String,
        targetPx: Int,
        lowMemory: Boolean = true,
        referer: String? = null
    ): Bitmap? = withContext(Dispatchers.IO) {
        val key = cacheKey(url, targetPx, lowMemory, referer)
        cache.get(key)?.let { return@withContext it }
        val bitmap = fetch(url, targetPx, lowMemory, referer) ?: return@withContext null
        cache.put(key, bitmap)
        bitmap
    }

    private fun cacheKey(url: String, targetPx: Int, lowMemory: Boolean, referer: String?): String =
        url + "|" + targetPx + "|" + (if (lowMemory) "565" else "888") + "|" + (referer ?: "")

    private fun fetch(url: String, targetPx: Int, lowMemory: Boolean, referer: String?): Bitmap? {
        for ((candidate, ref) in imageCandidates(url, referer)) {
            decode(candidate, targetPx, lowMemory, ref)?.let { return it }
        }
        return null
    }

    /**
     * 图片候选地址：
     * 1. 先按 https + 平台 Referer 取（微博等 CDN 不带 Referer 会 403）；
     * 2. 再试去掉 Referer（部分图床拒绝外站 Referer）；
     * 3. 最后退回 http（酷狗 p3.fx.kgimg.com 等老 CDN 的 https 证书不匹配）。
     * 每个候选都失败就返回 null，UI 显示占位底色，不抛异常。
     */
    internal fun imageCandidates(url: String, referer: String?): List<Pair<String, String?>> {
        val raw = url.trim()
        if (raw.isEmpty()) return emptyList()
        val withScheme = if (raw.startsWith("//")) "https:$raw" else raw
        val https = if (withScheme.startsWith("http://", ignoreCase = true)) {
            "https://" + withScheme.substring("http://".length)
        } else {
            withScheme
        }
        val out = LinkedHashSet<Pair<String, String?>>()
        if (https.startsWith("https://", ignoreCase = true)) {
            if (!referer.isNullOrBlank()) out.add(https to referer)
            out.add(https to null)
            val http = "http://" + https.substring("https://".length)
            if (!referer.isNullOrBlank()) out.add(http to referer)
            out.add(http to null)
        } else {
            if (!referer.isNullOrBlank()) out.add(withScheme to referer)
            out.add(withScheme to null)
        }
        return out.toList()
    }

    private fun decode(url: String, targetPx: Int, lowMemory: Boolean, referer: String?): Bitmap? {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", ExtractHttp.BROWSER_UA)
            .header("Accept", "image/*")
        if (!referer.isNullOrBlank()) builder.header("Referer", referer)
        return try {
            ExtractHttp.client.newCall(builder.build()).execute().use { response ->
                if (!response.isSuccessful) return null
                val bytes = response.body?.bytes() ?: return null
                if (bytes.size > MAX_BYTES_PER_IMAGE) return null

                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

                val options = BitmapFactory.Options().apply {
                    inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, targetPx)
                    inPreferredConfig = if (lowMemory) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
                }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun computeSampleSize(width: Int, height: Int, targetPx: Int): Int {
        if (targetPx <= 0) return 1
        var sample = 1
        while (width / (sample * 2) >= targetPx && height / (sample * 2) >= targetPx) {
            sample *= 2
        }
        return sample
    }
}

/**
 * 广场卡片用的远程图：加载中 / 失败都退回占位底色，永远不显示空白方块。
 *
 * [targetPx] 是期望的解码边长（dp 换算成 px 后传进来），用于降采样；
 * 同一个 url + 同一档尺寸只会解码一次（remember + LaunchedEffect 以 url / targetPx 为 key，
 * 离开组合时协程自动取消；用 LaunchedEffect 而不是 produceState 是为了避开
 * lint 的 ProduceStateDoesNotAssignValue 误报，行为等价）。
 */
@Composable
fun RemoteImage(
    url: String?,
    contentDescription: String?,
    modifier: Modifier,
    targetPx: Int,
    lowMemory: Boolean = true,
    referer: String? = null,
    placeholder: Color = MaterialTheme.colorScheme.surfaceVariant
) {
    if (url.isNullOrBlank()) {
        Box(modifier = modifier.background(placeholder))
        return
    }
    var image by remember(url, targetPx, lowMemory, referer) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(url, targetPx, lowMemory, referer) {
        image = LiveImageLoader.load(url, targetPx, lowMemory, referer)?.asImageBitmap()
    }
    val ready = image
    if (ready == null) {
        Box(modifier = modifier.background(placeholder))
    } else {
        Image(
            bitmap = ready,
            contentDescription = contentDescription,
            modifier = modifier,
            contentScale = ContentScale.Crop
        )
    }
}
