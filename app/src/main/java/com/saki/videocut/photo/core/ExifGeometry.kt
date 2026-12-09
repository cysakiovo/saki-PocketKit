// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 saki-LinkDeck contributors
package com.saki.videocut.photo.core

/**
 * EXIF 方向（Orientation）与"转正后"像素尺寸的换算。
 *
 * 纯 Kotlin，不引用 `android.*` / `androidx.exifinterface`，
 * 因此可以直接在 JVM 单测里验证；[com.saki.videocut.photoeditor.exif.ExifTools] 只负责取原始值。
 *
 * 方向取值沿用 EXIF 2.3 规范（与 `ExifInterface.ORIENTATION_*` 常量一致）：
 * 1 正常、2 水平翻转、3 旋转 180、4 垂直翻转、
 * 5 转置、6 顺时针 90、7 反转置、8 逆时针 90。
 * 其中 5~8 会让宽高互换。
 */
object ExifGeometry {

    const val ORIENTATION_UNDEFINED: Int = 0
    const val ORIENTATION_NORMAL: Int = 1
    const val ORIENTATION_FLIP_HORIZONTAL: Int = 2
    const val ORIENTATION_ROTATE_180: Int = 3
    const val ORIENTATION_FLIP_VERTICAL: Int = 4
    const val ORIENTATION_TRANSPOSE: Int = 5
    const val ORIENTATION_ROTATE_90: Int = 6
    const val ORIENTATION_TRANSVERSE: Int = 7
    const val ORIENTATION_ROTATE_270: Int = 8

    /** 该方向是否需要交换宽高（5~8）。非规范值一律按不交换处理。 */
    fun swapsAxes(orientation: Int): Boolean = orientation in ORIENTATION_TRANSPOSE..ORIENTATION_ROTATE_270

    /** 非法方向（0、负数、大于 8）归一成 [ORIENTATION_NORMAL]，避免上层再各写一遍兜底。 */
    fun normalizeOrientation(orientation: Int): Int =
        if (orientation in ORIENTATION_NORMAL..ORIENTATION_ROTATE_270) orientation else ORIENTATION_NORMAL

    /**
     * 把解码器给的原始宽高换算成"显示正确"的宽高。
     *
     * @param rawWidth 解码器报的宽度（未考虑方向）
     * @param rawHeight 解码器报的高度（未考虑方向）
     * @param orientation EXIF 方向值，非法值按 1 处理
     * @return 转正后的尺寸；任一原始边长 <= 0 时返回 [ImgSize] (0, 0)，调用方据此判空
     */
    fun effectiveSize(rawWidth: Int, rawHeight: Int, orientation: Int): ImgSize {
        val width = rawWidth.coerceAtLeast(0)
        val height = rawHeight.coerceAtLeast(0)
        if (width == 0 || height == 0) return ImgSize(0, 0)
        return if (swapsAxes(normalizeOrientation(orientation))) ImgSize(height, width) else ImgSize(width, height)
    }
}
