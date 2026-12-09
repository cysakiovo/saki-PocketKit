// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 cysakiovo
// H3
package com.saki.videocut.photo.batch

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.text.TextPaint
import com.saki.videocut.photo.core.ImgSize
import com.saki.videocut.photo.core.OverlayMath
import com.saki.videocut.photo.core.Placement

/**
 * 水印 / 贴纸的绘制层。
 *
 * 位置一律交给 S5 [OverlayMath.resolve]：锚点 + 宽度占比 + 边距占比算出图层框，
 * 再把文字或贴纸画进框里。调用 [draw] 之前，位图必须已经按 EXIF 方向转正，
 * 否则竖拍照片的水印会跑到画面外。
 */
object BatchRenderer {

    /** 锚点到画面边缘的留白占比较。 */
    private const val MARGIN_RATIO: Float = 0.03f

    /** 文字字号 = 画面宽 * 宽度占比 * 该系数。 */
    private const val FONT_SCALE: Float = 0.18f

    /** 字号下限，避免缩略图上文字小到看不见。 */
    private const val MIN_FONT_SIZE: Float = 10f

    /**
     * 在 [source] 的副本上绘制图层，返回新位图；[source] 不会被回收也不会被写入，
     * 由调用方决定何时 recycle。
     */
    fun draw(source: Bitmap, params: BatchParams, sticker: Bitmap?): Bitmap {
        val target = runCatching { source.copy(Bitmap.Config.ARGB_8888, true) }.getOrNull() ?: return source
        val canvas = Canvas(target)
        val image = ImgSize(target.width, target.height)
        when (params.op) {
            BatchOpKind.Watermark -> drawText(canvas, image, params)
            BatchOpKind.Sticker -> drawSticker(canvas, image, params, sticker)
            else -> Unit
        }
        return target
    }

    private fun drawText(canvas: Canvas, image: ImgSize, params: BatchParams) {
        val text = params.watermarkText
        if (text.isBlank() || !image.isValid) return
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = (image.width * params.widthRatioSafe * FONT_SCALE).coerceAtLeast(MIN_FONT_SIZE)
            alpha = (params.opacitySafe * 255f).toInt().coerceIn(0, 255)
            isFakeBoldText = true
            setShadowLayer(textSize * 0.10f, textSize * 0.03f, textSize * 0.03f, Color.BLACK)
        }
        val metrics = paint.fontMetrics
        val textWidth = paint.measureText(text).coerceAtLeast(1f)
        val textHeight = (metrics.descent - metrics.ascent).coerceAtLeast(1f)
        val placement = resolvePlacement(image, params, textWidth / textHeight)
        if (!isUsable(placement)) return
        val left = placement.left + (placement.width - textWidth) / 2f
        val baseline = placement.top + (placement.height - textHeight) / 2f - metrics.ascent
        canvas.drawText(text, left, baseline, paint)
    }

    private fun drawSticker(canvas: Canvas, image: ImgSize, params: BatchParams, sticker: Bitmap?) {
        if (sticker == null || sticker.isRecycled || !image.isValid) return
        val aspect = if (sticker.height > 0) sticker.width.toFloat() / sticker.height.toFloat() else 1f
        val placement = resolvePlacement(image, params, aspect)
        if (!isUsable(placement)) return
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            alpha = (params.opacitySafe * 255f).toInt().coerceIn(0, 255)
        }
        val src = Rect(0, 0, sticker.width, sticker.height)
        val dst = RectF(
            placement.left,
            placement.top,
            placement.left + placement.width,
            placement.top + placement.height,
        )
        canvas.drawBitmap(sticker, src, dst, paint)
    }

    private fun resolvePlacement(image: ImgSize, params: BatchParams, overlayAspect: Float): Placement =
        OverlayMath.resolve(
            anchor = params.anchor,
            cx = 0.5f,
            cy = 0.5f,
            widthRatio = params.widthRatioSafe,
            marginRatio = MARGIN_RATIO,
            rotationDeg = 0f,
            image = image,
            overlayAspect = overlayAspect,
        )

    private fun isUsable(placement: Placement): Boolean =
        placement.width > 0f && placement.height > 0f
}
