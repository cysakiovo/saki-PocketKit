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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** 网络图片：内存 LRU + 磁盘缓存，磁盘命中或下载后按 maxWidth 降采样解码。 */
object ImageCache {

    private val mem = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun peek(url: String): Bitmap? = mem.get(url)

    private val localMem = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private fun diskFile(context: Context, url: String): File {
        val md5 = MessageDigest.getInstance("MD5").digest(url.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val dir = File(context.cacheDir, "img").apply { mkdirs() }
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

    suspend fun load(context: Context, url: String, maxWidth: Int = 640): Bitmap? =
        withContext(Dispatchers.IO) {
            mem.get(url)?.let { return@withContext it }
            val file = diskFile(context, url)
            if (!file.exists() || file.length() <= 0L) {
                runCatching {
                    val req = Request.Builder().url(url).apply {
                        BiliHttp.cdnHeaders().forEach { (k, v) -> header(k, v) }
                    }.build()
                    BiliHttp.client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@runCatching
                        val tmp = File(file.parentFile, file.name + ".tmp")
                        resp.body?.byteStream()?.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                        if (tmp.length() > 0L) tmp.renameTo(file) else tmp.delete()
                    }
                }
            }
            val bmp = runCatching { decodeSampled({ file.inputStream() }, maxWidth) }.getOrNull()
            if (bmp != null) mem.put(url, bmp)
            bmp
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
    var bmp by remember(url) { mutableStateOf(url?.let { ImageCache.peek(it) }) }
    LaunchedEffect(url) {
        if (url.isNullOrBlank() || bmp != null) return@LaunchedEffect
        bmp = ImageCache.load(context, url, maxWidth)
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
