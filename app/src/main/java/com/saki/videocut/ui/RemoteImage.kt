package com.saki.videocut.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.saki.videocut.bili.BiliHttp
import com.saki.videocut.live.LiveImageLoader
import kotlinx.coroutines.delay
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** 网络图片：内存 LRU + 磁盘缓存，磁盘命中或下载后按 maxWidth 降采样解码。 */
object ImageCache {

    /** 内存缓存键：同一张图按不同 maxWidth 解码出来的位图不是同一份，必须分开存。 */
    private const val DEFAULT_MAX_WIDTH = 640

    private fun keyOf(url: String, maxWidth: Int): String = url + "@" + maxWidth

    private val mem = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun peek(url: String): Bitmap? = mem.get(keyOf(url, DEFAULT_MAX_WIDTH))

    fun peek(url: String, maxWidth: Int): Bitmap? = mem.get(keyOf(url, maxWidth))

    private val localMem = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    /** MD5 实例复用（MessageDigest 非线程安全，按线程各留一份）。 */
    private val md5Local = object : ThreadLocal<MessageDigest>() {
        override fun initialValue(): MessageDigest = MessageDigest.getInstance("MD5")
    }

    /** 磁盘缓存上限：超过后按修改时间从旧到新删，避免缓存目录无限增长。 */
    private const val DISK_MAX_BYTES = 64L * 1024 * 1024
    private const val DISK_MAX_FILES = 400
    private const val TMP_STALE_MS = 10L * 60 * 1000
    private const val TRIM_INTERVAL_MS = 60L * 1000

    @Volatile
    private var lastTrimAt = 0L

    private fun trimDisk(dir: File) {
        val now = System.currentTimeMillis()
        if (now - lastTrimAt < TRIM_INTERVAL_MS) return
        lastTrimAt = now
        val files = dir.listFiles() ?: return
        // 下载中途崩掉留下的 .tmp：只删 10 分钟前的，避免误删正在写的临时文件
        files.forEach { f ->
            if (f.name.endsWith(".tmp") && now - f.lastModified() > TMP_STALE_MS) {
                runCatching { f.delete() }
            }
        }
        val jpgs = files.filter { it.isFile && it.name.endsWith(".jpg") }
            .sortedByDescending { it.lastModified() }
        var total = 0L
        var kept = 0
        jpgs.forEach { f ->
            total += f.length()
            kept++
            if (total > DISK_MAX_BYTES || kept > DISK_MAX_FILES) {
                runCatching { f.delete() }
            }
        }
    }

    private fun diskFile(context: Context, url: String): File {
        val md5 = md5Local.get()!!.digest(url.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val dir = File(context.cacheDir, "img").apply { mkdirs() }
        trimDisk(dir)
        return File(dir, "$md5.jpg")
    }

    private fun decodeSampled(open: () -> InputStream?, maxWidth: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val w = bounds.outWidth
        var sample = 1
        while (maxWidth > 0 && w / sample > maxWidth) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return open()?.use { BitmapFactory.decodeStream(it, null, opts) }
    }

    /** 同一 url + 尺寸的并发请求只下载/解码一次，其余协程等同一份结果。 */
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<Bitmap?>>()

    suspend fun load(context: Context, url: String, maxWidth: Int = 640): Bitmap? {
        val key = keyOf(url, maxWidth)
        mem.get(key)?.let { return it }
        val mine = CompletableDeferred<Bitmap?>()
        val running = inFlight.putIfAbsent(key, mine)
        if (running != null) return running.await()
        return try {
            val bmp = withContext(Dispatchers.IO) { loadBlocking(context, url, maxWidth, key) }
            mine.complete(bmp)
            bmp
        } catch (t: Throwable) {
            mine.complete(null)
            throw t
        } finally {
            if (inFlight[key] === mine) inFlight.remove(key)
        }
    }

    private fun loadBlocking(context: Context, url: String, maxWidth: Int, key: String): Bitmap? {
        mem.get(key)?.let { return it }
        val file = diskFile(context, url)
        if (!file.exists() || file.length() <= 0L) downloadToCache(file, url)
        var bmp = runCatching { decodeSampled({ file.inputStream() }, maxWidth) }.getOrNull()
        if (bmp == null) {
            // 缓存文件可能是截断/错误页/内容不完整：删掉重新下载一次，避免坏缓存一直失配。
            runCatching { file.delete() }
            if (downloadToCache(file, url)) {
                bmp = runCatching { decodeSampled({ file.inputStream() }, maxWidth) }.getOrNull()
            }
        }
        if (bmp != null) mem.put(key, bmp)
        return bmp
    }

    /** 图片下载：https + Referer → 无 Referer → http，最多 4 个候选；全部失败才返回 false。 */
    private fun downloadToCache(file: File, url: String): Boolean {
        val base = BiliHttp.cdnHeaders()
        val referer = base.entries.firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value
        val candidates = LiveImageLoader.imageCandidates(url, referer)
        for ((candidate, ref) in candidates) {
            val ok = runCatching {
                val req = Request.Builder().url(candidate).apply {
                    base.forEach { (k, v) ->
                        if (!k.equals("Referer", ignoreCase = true)) header(k, v)
                    }
                    header("Accept", "image/avif,image/webp,image/png,image/*;q=0.8,*/*;q=0.5")
                    if (!ref.isNullOrBlank()) header("Referer", ref)
                }.build()
                BiliHttp.client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use false
                    val body = resp.body ?: return@use false
                    val tmp = File(file.parentFile, file.name + ".tmp")
                    body.byteStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
                    if (tmp.length() > 0L) tmp.renameTo(file) else {
                        tmp.delete()
                        false
                    }
                }
            }.getOrDefault(false)
            if (ok && file.exists() && file.length() > 0L) return true
        }
        return false
    }

    /** 本地图片（背景用），按 maxWidth 降采样，避免大图 OOM；同一 uri + 尺寸只解码一次。 */
    suspend fun loadLocal(context: Context, uri: String, maxWidth: Int = 1440): Bitmap? =
        withContext(Dispatchers.IO) {
            val key = "local|" + uri + "|" + maxWidth
            localMem.get(key)?.let { return@withContext it }
            val bmp = runCatching {
                val open = { context.contentResolver.openInputStream(android.net.Uri.parse(uri)) }
                decodeSampled(open, maxWidth)
            }.getOrNull()
            if (bmp != null) localMem.put(key, bmp)
            bmp
        }
}

@Composable
fun RemoteImage(
    url: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    placeholder: ImageVector = Icons.Outlined.Image,
    maxWidth: Int = 640
) {
    val context = LocalContext.current
    var bmp by remember(url, maxWidth) { mutableStateOf(url?.let { ImageCache.peek(it, maxWidth) }) }
    LaunchedEffect(url, maxWidth) {
        if (url.isNullOrBlank() || bmp != null) return@LaunchedEffect
        // 偶发失败（连接重置 / CDN 5xx）自动隔 500ms 重试一次，避免卡片永久停在占位图。
        val first = runCatching { ImageCache.load(context, url, maxWidth) }.getOrNull()
        bmp = if (first != null) first else {
            delay(500)
            runCatching { ImageCache.load(context, url, maxWidth) }.getOrNull()
        }
    }
    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
        contentAlignment = Alignment.Center
    ) {
        val b = bmp
        if (b != null) {
            Image(
                bitmap = b.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale
            )
        } else {
            Icon(
                imageVector = placeholder,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier.size(26.dp)
            )
        }
    }
}
