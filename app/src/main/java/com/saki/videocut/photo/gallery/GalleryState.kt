// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 saki-LinkDeck contributors
package com.saki.videocut.photo.gallery

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import com.saki.videocut.photoeditor.decode.SafeBitmapDecoder
import com.saki.videocut.photoeditor.decode.MemoryBudget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 缩略图解码的像素预算：长边 240px，最多 240x240，约 230KB/张（ARGB_8888）。 */
private const val THUMB_MAX_EDGE = 240
private const val THUMB_MAX_PIXELS = 240L * 240L

/** 缓存上限下限 4MB、上限 32MB，默认取堆的 1/8。 */
private const val MIN_CACHE_BYTES = 4L * 1024L * 1024L
private const val MAX_CACHE_BYTES = 32L * 1024L * 1024L

/**
 * 按堆大小算缩略图缓存上限。
 *
 * 用 maxMemory 而不是 availableHeapBytes：可用堆会随着虚拟机抖动，
 * 缓存上限跟着抖动会让缩略图反复淘汰、反复解码。
 */
fun defaultThumbCacheBytes(): Int {
    val bytes = (MemoryBudget.totalHeapBytes() / 8L)
        .coerceAtMost(MAX_CACHE_BYTES)
        .coerceAtLeast(MIN_CACHE_BYTES)
    return bytes.toInt()
}

/**
 * 图库状态：已选图片（有序）+ 缩略图内存缓存。
 *
 * 只持有 Uri 字符串，不持有 Bitmap 的强引用链条；位图全部走 [ThumbnailCache]，
 * 内存压力由 LRU 上限兜住，离开图片模式时整体清空。
 */
@Stable
class GalleryState(cacheBytes: Int = defaultThumbCacheBytes()) {

    private val picksRef = mutableStateListOf<Uri>()

    /** 已选图片，顺序即批量处理（H3）的顺序。 */
    val picks: List<Uri> get() = picksRef

    val selectedCount: Int get() = picksRef.size

    private val thumbnails = ThumbnailCache(cacheBytes)

    fun isSelected(uri: Uri): Boolean = picksRef.contains(uri)

    fun indexOf(uri: Uri): Int = picksRef.indexOf(uri)

    /** 用系统相册的返回结果整体替换已选列表；超出上限的部分截断。 */
    fun setPicks(uris: List<Uri>) {
        val capped = if (uris.size > MAX_SELECTION) uris.subList(0, MAX_SELECTION) else uris
        picksRef.clear()
        picksRef.addAll(capped)
    }

    fun append(uris: List<Uri>) {
        for (uri in uris) {
            if (picksRef.size >= MAX_SELECTION) break
            if (!picksRef.contains(uri)) picksRef.add(uri)
        }
    }

    fun remove(uri: Uri) {
        picksRef.remove(uri)
    }

    fun clear() {
        picksRef.clear()
        thumbnails.evictAll()
    }

    /** 取缩略图：命中缓存直接返回，否则经 SafeBitmapDecoder 降采样解码后入缓存。 */
    suspend fun thumbnail(context: Context, uri: Uri): Bitmap? = thumbnails.load(context, uri)

    /** 释放全部位图引用；离开图片模式时调用，交给 GC 回收。 */
    fun trim() {
        thumbnails.evictAll()
    }

    companion object {
        /** 相册一次最多选多少张：ActivityResultContracts.PickMultipleVisualMedia 不接受 Int.MAX_VALUE。 */
        const val MAX_SELECTION = 100
    }
}

/**
 * rememberSaveable 用的 Saver：只存 Uri 字符串，进程重建后能还原已选列表；
 * 缩略图缓存没有持久化价值，重建后按需重新解码。
 *
 * 用 listSaver 而不是手写 Saver：它内部会把 List 转成 ArrayList，
 * 那是 Bundle 允许的类型；直接返回 listOf 会被 SaveableStateRegistry 的
 * "cannot be saved using the current SaveableStateRegistry" 拦下。
 */
val GalleryStateSaver: Saver<GalleryState, Any> = listSaver<GalleryState, String>(
    save = { state -> state.picks.map { it.toString() } },
    restore = { saved -> GalleryState().apply { setPicks(saved.map { raw -> Uri.parse(raw) }) } }
)

/**
 * 缩略图 LRU 缓存。
 *
 * 1. 以字节数计量而不是条数：一张 240px 缩略图约 230KB，100 张约 23MB，
 *    按条数封顶会在大图上直接 OOM；
 * 2. 淘汰时不 recycle：Compose 可能正在绘制这张位图，回收会抛
 *    "Canvas: trying to use a recycled bitmap"，交给 GC 更安全；
 * 3. 解码一律走 SafeBitmapDecoder（先探尺寸再算 inSampleSize），禁止 BitmapFactory 直读。
 */
private class ThumbnailCache(maxBytes: Int) {

    private val lru = object : LruCache<String, Bitmap>(maxBytes.coerceAtLeast(1)) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun evictAll() {
        lru.evictAll()
    }

    suspend fun load(context: Context, uri: Uri): Bitmap? {
        lru.get(uri.toString())?.let { return it }
        val decoded = withContext(Dispatchers.IO) {
            try {
                scaleDown(SafeBitmapDecoder.decodeForPreview(context, uri, THUMB_MAX_PIXELS).bitmap)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Error) {
                // 极端情况下的解码 OOM：不让整页崩掉，格子显示"读不出来"
                null
            } catch (e: Exception) {
                null
            }
        } ?: return null
        lru.put(uri.toString(), decoded)
        return decoded
    }

    /** 长边压到 [THUMB_MAX_EDGE] 以内，避免平板大格子里缓存一堆 2MP 位图。 */
    private fun scaleDown(source: Bitmap): Bitmap {
        val longest = maxOf(source.width, source.height)
        if (longest <= THUMB_MAX_EDGE) return source
        val ratio = THUMB_MAX_EDGE.toFloat() / longest
        val width = (source.width * ratio).toInt().coerceAtLeast(1)
        val height = (source.height * ratio).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(source, width, height, true)
        // 缩放产生的是新位图，原图还没交出去，可以立刻回收压峰值
        if (scaled !== source) source.recycle()
        return scaled
    }
}
