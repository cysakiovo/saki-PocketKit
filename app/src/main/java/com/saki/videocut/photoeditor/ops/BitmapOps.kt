// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 saki-LinkDeck contributors
package com.saki.videocut.photoeditor.ops

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.saki.videocut.photoeditor.session.NormalizedRect
import com.saki.videocut.photoeditor.session.PhotoOp
import kotlinx.coroutines.yield
import kotlin.math.min

/**
 * 位图几何操作：全部自研，Matrix / createBitmap / 分块缩放。
 *
 * 约定：任何函数都**不会**回收调用方传入的位图；
 * 只有函数内部自己创建的中间位图会被回收（降低峰值内存）。
 */
object BitmapOps {

    private const val TILE = 512

    suspend fun apply(source: Bitmap, op: PhotoOp, onProgress: (Float) -> Unit = {}): Bitmap =
        when (op) {
            is PhotoOp.Crop -> crop(source, op.rect, onProgress)
            is PhotoOp.Rotate -> rotate(source, op.degrees, onProgress)
            is PhotoOp.Flip -> flip(source, op.horizontal, op.vertical, onProgress)
            is PhotoOp.Resize -> resize(source, op.width, op.height, onProgress)
        }

    /**
     * 按日志顺序重放全部 op。
     *
     * @param recycleSource 为 true 时，若结果不是 [source] 本身则回收 source（仅导出管线用）。
     */
    suspend fun applyAll(
        source: Bitmap,
        ops: List<PhotoOp>,
        onProgress: (Float) -> Unit = {},
        recycleSource: Boolean = false
    ): Bitmap {
        var current = source
        var owned = false
        val total = ops.size.coerceAtLeast(1)
        ops.forEachIndexed { index, op ->
            val next = apply(current, op) { step -> onProgress((index + step) / total) }
            val replaced = next !== current
            if (owned && replaced) current.recycle()
            if (replaced) owned = true
            current = next
            yield()
        }
        onProgress(1f)
        if (recycleSource && current !== source) source.recycle()
        return current
    }

    suspend fun crop(source: Bitmap, rect: NormalizedRect, onProgress: (Float) -> Unit = {}): Bitmap {
        yield()
        val px = rect.toPixelRect(source.width, source.height)
        onProgress(1f)
        if (px.width <= 0 || px.height <= 0) return source
        if (px.width == source.width && px.height == source.height && px.left == 0 && px.top == 0) return source
        return Bitmap.createBitmap(source, px.left, px.top, px.width, px.height)
    }

    suspend fun rotate(source: Bitmap, degrees: Int, onProgress: (Float) -> Unit = {}): Bitmap {
        yield()
        val normalized = ((degrees % 360) + 360) % 360
        onProgress(1f)
        if (normalized == 0) return source
        val matrix = Matrix().apply { postRotate(normalized.toFloat()) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    suspend fun flip(
        source: Bitmap,
        horizontal: Boolean,
        vertical: Boolean,
        onProgress: (Float) -> Unit = {}
    ): Bitmap {
        yield()
        onProgress(1f)
        if (!horizontal && !vertical) return source
        val matrix = Matrix().apply {
            postScale(
                if (horizontal) -1f else 1f,
                if (vertical) -1f else 1f,
                source.width / 2f,
                source.height / 2f
            )
        }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    /**
     * 调整尺寸：先按 2 的幂整除逐级折半（等价 inSampleSize，避免一次性大幅缩小产生锯齿），
     * 再分块绘制到目标尺寸，每块之间让出线程以便取消。
     */
    suspend fun resize(
        source: Bitmap,
        width: Int,
        height: Int,
        onProgress: (Float) -> Unit = {}
    ): Bitmap {
        val targetWidth = width.coerceAtLeast(1)
        val targetHeight = height.coerceAtLeast(1)
        if (targetWidth == source.width && targetHeight == source.height) {
            onProgress(1f)
            return source
        }
        val halvings = mutableListOf<Pair<Int, Int>>()
        var w = source.width
        var h = source.height
        while (w / 2 >= targetWidth && h / 2 >= targetHeight && w >= 2 && h >= 2) {
            w /= 2
            h /= 2
            halvings.add(w to h)
        }
        val total = halvings.size + 1
        var current = source
        var owned = false
        var step = 0
        halvings.forEach { (halfWidth, halfHeight) ->
            val half = scaleChunked(current, halfWidth, halfHeight)
            if (owned) current.recycle()
            current = half
            owned = true
            step++
            onProgress(step.toFloat() / total)
            yield()
        }
        val out = scaleChunked(current, targetWidth, targetHeight)
        if (owned && out !== current) current.recycle()
        onProgress(1f)
        return out
    }

    private suspend fun scaleChunked(source: Bitmap, width: Int, height: Int): Bitmap {
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        val scaleX = width.toFloat() / source.width
        val scaleY = height.toFloat() / source.height
        var y = 0
        while (y < source.height) {
            val bottom = min(y + TILE, source.height)
            var x = 0
            while (x < source.width) {
                val right = min(x + TILE, source.width)
                canvas.drawBitmap(
                    source,
                    Rect(x, y, right, bottom),
                    RectF(x * scaleX, y * scaleY, right * scaleX, bottom * scaleY),
                    paint
                )
                x += TILE
            }
            y += TILE
            yield()
        }
        return out
    }
}
