// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 saki-LinkDeck contributors
package com.saki.videocut.photoeditor.session

import kotlin.math.roundToInt

/** 整数像素矩形（纯 Kotlin，便于 JVM 单测）。 */
data class PixelRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/**
 * 归一化裁剪矩形（0..1，相对当前位图坐标系）。
 *
 * 裁剪操作只记归一化坐标，重放时再换算成像素，
 * 因此旋转/翻转之后再裁剪不需要任何坐标逆映射。
 */
data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    val isValid: Boolean
        get() = left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite()

    val isEmpty: Boolean get() = !isValid || width <= 0f || height <= 0f

    fun sanitized(): NormalizedRect {
        if (!isValid) return Full
        val l = left.coerceIn(0f, 1f)
        val t = top.coerceIn(0f, 1f)
        val r = right.coerceIn(0f, 1f)
        val b = bottom.coerceIn(0f, 1f)
        return NormalizedRect(minOf(l, r), minOf(t, b), maxOf(l, r), maxOf(t, b))
    }

    /** 换算成 [width] x [height] 位图上的像素矩形，保证宽高至少 1 像素且不出界。 */
    fun toPixelRect(width: Int, height: Int): PixelRect {
        if (width <= 0 || height <= 0) return PixelRect(0, 0, 0, 0)
        val safe = sanitized()
        val l = (safe.left * width).roundToInt().coerceIn(0, width - 1)
        val t = (safe.top * height).roundToInt().coerceIn(0, height - 1)
        val r = (safe.right * width).roundToInt().coerceIn((l + 1).coerceAtMost(width), width)
        val b = (safe.bottom * height).roundToInt().coerceIn((t + 1).coerceAtMost(height), height)
        return PixelRect(l, t, r, b)
    }

    companion object {
        val Full = NormalizedRect(0f, 0f, 1f, 1f)

        fun fromPixelRect(rect: PixelRect, width: Int, height: Int): NormalizedRect {
            if (width <= 0 || height <= 0) return Full
            return NormalizedRect(
                left = rect.left.toFloat() / width,
                top = rect.top.toFloat() / height,
                right = rect.right.toFloat() / width,
                bottom = rect.bottom.toFloat() / height
            ).sanitized()
        }
    }
}
