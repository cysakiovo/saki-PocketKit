// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 saki-LinkDeck contributors
package com.saki.videocut.photo.core

import com.saki.videocut.photo.model.PresetLayer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * 已按 EXIF 方向转正后的有效宽高。
 *
 * 只描述像素尺寸，不含任何 ExifInterface 类型，方便在 JVM 单测里直接构造。
 */
data class ImgSize(val width: Int, val height: Int) {

    /** 宽高都大于 0 才算有效，避免除零。 */
    val isValid: Boolean get() = width > 0 && height > 0

    /** 宽高比（宽 / 高）；无效尺寸返回 0。 */
    val aspect: Float get() = if (isValid) width.toFloat() / height.toFloat() else 0f
}

/**
 * 叠加层在目标图上的像素位置（左上角 + 尺寸 + 旋转）。
 *
 * 坐标系原点在图片左上角，单位是目标图像素，未做 EXIF / 视图缩放换算。
 */
data class Placement(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
    val rotationDeg: Float = 0f,
) {
    val centerX: Float get() = left + width / 2f
    val centerY: Float get() = top + height / 2f
    val right: Float get() = left + width
    val bottom: Float get() = top + height
}

/** 轴对齐矩形，用于旋转后的外接框。 */
data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

/**
 * 叠加层几何换算（批量水印 / 贴纸用）。
 *
 * 预设里的位置与尺寸全部是相对图片宽高的比例，这里负责按目标图分辨率换算成像素。
 * 纯 Kotlin，不依赖 Compose 运行时，也不依赖 `android.*`。
 */
object OverlayMath {

    const val ANCHOR_TOP_LEFT: String = "TOP_LEFT"
    const val ANCHOR_TOP_CENTER: String = "TOP_CENTER"
    const val ANCHOR_TOP_RIGHT: String = "TOP_RIGHT"
    const val ANCHOR_LEFT_CENTER: String = "LEFT_CENTER"
    const val ANCHOR_CENTER: String = "CENTER"
    const val ANCHOR_RIGHT_CENTER: String = "RIGHT_CENTER"
    const val ANCHOR_BOTTOM_LEFT: String = "BOTTOM_LEFT"
    const val ANCHOR_BOTTOM_CENTER: String = "BOTTOM_CENTER"
    const val ANCHOR_BOTTOM_RIGHT: String = "BOTTOM_RIGHT"

    /**
     * 把预设图层换算成目标图上的像素位置。
     *
     * @param overlayAspect 叠加层自身的宽高比（宽 / 高）；贴纸取 `stickerAspect`，
     * 文字按排版结果传入。传 0、负数或 NaN 时按正方形（1:1）处理。
     */
    fun resolve(layer: PresetLayer, image: ImgSize, overlayAspect: Float): Placement =
        resolve(
            anchor = layer.anchor,
            cx = layer.cx,
            cy = layer.cy,
            widthRatio = layer.widthRatio,
            marginRatio = layer.marginRatio,
            rotationDeg = layer.rotationDeg,
            image = image,
            overlayAspect = overlayAspect,
        )

    /**
     * 不依赖 [PresetLayer] 的重载：批量任务里如果只想套用固定参数，可以直接调它。
     *
     * - [anchor] 为 null 或未知值时按自由位置处理，用 [cx] / [cy] 指定中心点；
     * - 锚点模式忽略 [cx] / [cy]，用 [marginRatio] 确定离边缘的距离；
     * - 结果会被钳制在图片内（叠加层比图片还大时贴左上角，不缩放）。
     */
    fun resolve(
        anchor: String?,
        cx: Float,
        cy: Float,
        widthRatio: Float,
        marginRatio: Float,
        rotationDeg: Float,
        image: ImgSize,
        overlayAspect: Float,
    ): Placement {
        if (!image.isValid) return Placement(0f, 0f, 0f, 0f, rotationDeg)

        val width = image.width * widthRatio.safeRatio()
        val aspect = if (overlayAspect.isFinite() && overlayAspect > 0f) overlayAspect else 1f
        val height = width / aspect
        val margin = image.width * marginRatio.safeRatio()

        var left: Float
        var top: Float
        when (anchor?.trim()?.uppercase()) {
            ANCHOR_TOP_LEFT -> {
                left = margin
                top = margin
            }
            ANCHOR_TOP_CENTER -> {
                left = (image.width - width) / 2f
                top = margin
            }
            ANCHOR_TOP_RIGHT -> {
                left = image.width - width - margin
                top = margin
            }
            ANCHOR_LEFT_CENTER -> {
                left = margin
                top = (image.height - height) / 2f
            }
            ANCHOR_CENTER -> {
                left = (image.width - width) / 2f
                top = (image.height - height) / 2f
            }
            ANCHOR_RIGHT_CENTER -> {
                left = image.width - width - margin
                top = (image.height - height) / 2f
            }
            ANCHOR_BOTTOM_LEFT -> {
                left = margin
                top = image.height - height - margin
            }
            ANCHOR_BOTTOM_CENTER -> {
                left = (image.width - width) / 2f
                top = image.height - height - margin
            }
            ANCHOR_BOTTOM_RIGHT -> {
                left = image.width - width - margin
                top = image.height - height - margin
            }
            else -> {
                left = image.width * cx.safeRatio() - width / 2f
                top = image.height * cy.safeRatio() - height / 2f
            }
        }

        left = left.coerceIn(0f, (image.width - width).coerceAtLeast(0f))
        top = top.coerceIn(0f, (image.height - height).coerceAtLeast(0f))
        return Placement(left, top, width, height, rotationDeg)
    }

    /**
     * 按宽高比给图片分组：以第一张为基准，相对差不超过 [tolerance] 的算相似（同比例不同分辨率）。
     *
     * 宽或高为 0 的尺寸算异类，不参与比较也不会抛异常；列表为空时 [AspectGroups.baseIndex] 为 -1。
     */
    fun groupByAspect(sizes: List<ImgSize>, tolerance: Float = 0.02f): AspectGroups {
        if (sizes.isEmpty()) return AspectGroups(-1, emptyList(), emptyList())

        val limit = if (tolerance.isFinite()) abs(tolerance) else 0f
        val base = sizes[0].aspect
        val similar = ArrayList<Int>(sizes.size)
        val outliers = ArrayList<Int>(sizes.size)

        if (base <= 0f) {
            // 基准本身无效：只把第一张留在相似组，其余全部算异类
            similar.add(0)
            for (i in 1 until sizes.size) outliers.add(i)
            return AspectGroups(0, similar, outliers)
        }

        sizes.forEachIndexed { index, size ->
            val aspect = size.aspect
            if (aspect > 0f && abs(aspect - base) / base <= limit) {
                similar.add(index)
            } else {
                outliers.add(index)
            }
        }
        return AspectGroups(0, similar, outliers)
    }

    /** 旋转后的轴对齐外接框（绕自身中心旋转，不裁剪）。 */
    fun rotatedBounds(placement: Placement): Bounds {
        val radians = Math.toRadians(placement.rotationDeg.toDouble())
        val cosValue = abs(cos(radians)).toFloat()
        val sinValue = abs(sin(radians)).toFloat()
        val halfWidth = placement.width / 2f
        val halfHeight = placement.height / 2f
        val extentX = halfWidth * cosValue + halfHeight * sinValue
        val extentY = halfWidth * sinValue + halfHeight * cosValue
        return Bounds(
            placement.centerX - extentX,
            placement.centerY - extentY,
            placement.centerX + extentX,
            placement.centerY + extentY,
        )
    }

    /** 把外接框裁进图片范围；图片无效时返回全 0。 */
    fun clampToImage(bounds: Bounds, image: ImgSize): Bounds {
        if (!image.isValid) return Bounds(0f, 0f, 0f, 0f)
        return Bounds(
            bounds.left.coerceIn(0f, image.width.toFloat()),
            bounds.top.coerceIn(0f, image.height.toFloat()),
            bounds.right.coerceIn(0f, image.width.toFloat()),
            bounds.bottom.coerceIn(0f, image.height.toFloat()),
        )
    }

    /** 比例非法（NaN / 无穷 / 负数）时按 0 处理，避免把 NaN 传进绘制管线。 */
    private fun Float.safeRatio(): Float = if (isFinite()) coerceAtLeast(0f) else 0f

    /**
     * 分组结果。
     *
     * @param baseIndex 基准图下标；空列表为 -1
     * @param similar 与基准宽高比接近的下标（含基准自己）
     * @param outliers 宽高比差异过大或尺寸无效的下标
     */
    class AspectGroups(
        val baseIndex: Int,
        val similar: List<Int>,
        val outliers: List<Int>,
    )
}
