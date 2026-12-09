// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 saki-LinkDeck contributors
package com.saki.videocut.photo.core

import com.saki.videocut.photo.model.PresetLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [OverlayMath] 的纯 JVM 单测：比例换算、锚点定位、边界钳制、宽高比分组。
 */
class OverlayMathTest {

    private val delta = 0.001f

    private fun layer(
        anchor: String? = null,
        cx: Float = 0.5f,
        cy: Float = 0.5f,
        widthRatio: Float = 0.2f,
        marginRatio: Float = 0.03f,
        rotationDeg: Float = 0f,
    ) = PresetLayer(
        type = "sticker",
        anchor = anchor,
        cx = cx,
        cy = cy,
        widthRatio = widthRatio,
        marginRatio = marginRatio,
        rotationDeg = rotationDeg,
    )

    // ---------- 同比例不同分辨率 ----------

    @Test
    fun resolve_isProportionalBetween1080pAnd4k() {
        val hd = ImgSize(1920, 1080)
        val uhd = ImgSize(3840, 2160)
        val preset = layer(anchor = OverlayMath.ANCHOR_TOP_RIGHT)

        val hdPlacement = OverlayMath.resolve(preset, hd, 2f)
        val uhdPlacement = OverlayMath.resolve(preset, uhd, 2f)

        assertEquals(hdPlacement.left * 2f, uhdPlacement.left, delta)
        assertEquals(hdPlacement.top * 2f, uhdPlacement.top, delta)
        assertEquals(hdPlacement.width * 2f, uhdPlacement.width, delta)
        assertEquals(hdPlacement.height * 2f, uhdPlacement.height, delta)
        // 4K 上应贴住右上角，距右边缘 1920 * 0.03 * 2
        assertEquals(3840f - uhdPlacement.width - 115.2f, uhdPlacement.left, delta)
    }

    @Test
    fun resolve_keepsOverlayInsideImage() {
        val image = ImgSize(1920, 1080)
        val placement = OverlayMath.resolve(layer(anchor = OverlayMath.ANCHOR_BOTTOM_RIGHT), image, 2.5f)
        assertTrue(placement.left >= 0f)
        assertTrue(placement.top >= 0f)
        assertTrue(placement.right <= image.width.toFloat())
        assertTrue(placement.bottom <= image.height.toFloat())
    }

    // ---------- 自由位置 ----------

    @Test
    fun resolve_freePositionUsesCenterRatios() {
        val placement = OverlayMath.resolve(
            layer(cx = 0.5f, cy = 0.5f, widthRatio = 0.4f),
            ImgSize(1000, 500),
            2f,
        )
        assertEquals(300f, placement.left, delta)
        assertEquals(150f, placement.top, delta)
        assertEquals(400f, placement.width, delta)
        assertEquals(200f, placement.height, delta)
    }

    @Test
    fun resolve_clampsFreePositionAtEdges() {
        val placement = OverlayMath.resolve(layer(cx = 0f, cy = 0f), ImgSize(1000, 800), 2f)
        assertEquals(0f, placement.left, delta)
        assertEquals(0f, placement.top, delta)
    }

    @Test
    fun resolve_clampsOversizedOverlayToOrigin() {
        val placement = OverlayMath.resolve(layer(widthRatio = 2f), ImgSize(1000, 800), 1f)
        assertEquals(0f, placement.left, delta)
        assertEquals(0f, placement.top, delta)
        assertEquals(2000f, placement.width, delta)
    }

    // ---------- 九种锚点 ----------

    @Test
    fun resolve_anchorsWithMargin() {
        val image = ImgSize(1000, 800)
        // 宽 200、宽高比 2 -> 高 100；边距 = 1000 * 0.03 = 30
        fun at(anchor: String) =
            OverlayMath.resolve(layer(anchor = anchor), image, 2f)

        assertEquals(30f, at(OverlayMath.ANCHOR_TOP_LEFT).left, delta)
        assertEquals(30f, at(OverlayMath.ANCHOR_TOP_LEFT).top, delta)

        assertEquals(400f, at(OverlayMath.ANCHOR_TOP_CENTER).left, delta)
        assertEquals(30f, at(OverlayMath.ANCHOR_TOP_CENTER).top, delta)

        assertEquals(770f, at(OverlayMath.ANCHOR_TOP_RIGHT).left, delta)
        assertEquals(30f, at(OverlayMath.ANCHOR_TOP_RIGHT).top, delta)

        assertEquals(30f, at(OverlayMath.ANCHOR_LEFT_CENTER).left, delta)
        assertEquals(350f, at(OverlayMath.ANCHOR_LEFT_CENTER).top, delta)

        assertEquals(400f, at(OverlayMath.ANCHOR_CENTER).left, delta)
        assertEquals(350f, at(OverlayMath.ANCHOR_CENTER).top, delta)

        assertEquals(770f, at(OverlayMath.ANCHOR_RIGHT_CENTER).left, delta)
        assertEquals(350f, at(OverlayMath.ANCHOR_RIGHT_CENTER).top, delta)

        assertEquals(30f, at(OverlayMath.ANCHOR_BOTTOM_LEFT).left, delta)
        assertEquals(670f, at(OverlayMath.ANCHOR_BOTTOM_LEFT).top, delta)

        assertEquals(400f, at(OverlayMath.ANCHOR_BOTTOM_CENTER).left, delta)
        assertEquals(670f, at(OverlayMath.ANCHOR_BOTTOM_CENTER).top, delta)

        assertEquals(770f, at(OverlayMath.ANCHOR_BOTTOM_RIGHT).left, delta)
        assertEquals(670f, at(OverlayMath.ANCHOR_BOTTOM_RIGHT).top, delta)
    }

    @Test
    fun resolve_unknownAnchorFallsBackToFreePosition() {
        val placement = OverlayMath.resolve(layer(anchor = "SOMEWHERE"), ImgSize(1000, 800), 2f)
        // cx/cy 默认 0.5 -> 居中
        assertEquals(400f, placement.left, delta)
        assertEquals(350f, placement.top, delta)
    }

    // ---------- 旋转 ----------

    @Test
    fun resolve_keepsRotationAsIs() {
        val placement = OverlayMath.resolve(layer(rotationDeg = 30f), ImgSize(1000, 800), 1f)
        assertEquals(30f, placement.rotationDeg, delta)
    }

    @Test
    fun rotatedBounds_expandsForQuarterTurn() {
        val bounds = OverlayMath.rotatedBounds(Placement(0f, 0f, 100f, 50f, 90f))
        assertEquals(25f, bounds.left, delta)
        assertEquals(-25f, bounds.top, delta)
        assertEquals(75f, bounds.right, delta)
        assertEquals(75f, bounds.bottom, delta)
    }

    @Test
    fun rotatedBounds_sameForZeroRotation() {
        val placement = Placement(10f, 20f, 100f, 50f, 0f)
        val bounds = OverlayMath.rotatedBounds(placement)
        assertEquals(placement.left, bounds.left, delta)
        assertEquals(placement.top, bounds.top, delta)
        assertEquals(placement.right, bounds.right, delta)
        assertEquals(placement.bottom, bounds.bottom, delta)
    }

    @Test
    fun clampToImage_cropsOutOfBoundsPart() {
        val bounds = OverlayMath.clampToImage(Bounds(-10f, -10f, 1200f, 900f), ImgSize(1000, 800))
        assertEquals(0f, bounds.left, delta)
        assertEquals(0f, bounds.top, delta)
        assertEquals(1000f, bounds.right, delta)
        assertEquals(800f, bounds.bottom, delta)
    }

    // ---------- 异常输入 ----------

    @Test
    fun resolve_returnsZeroPlacementForInvalidImage() {
        val zero = OverlayMath.resolve(layer(anchor = OverlayMath.ANCHOR_CENTER), ImgSize(0, 0), 2f)
        assertEquals(0f, zero.width, delta)
        assertEquals(0f, zero.left, delta)

        val negative = OverlayMath.resolve(layer(), ImgSize(-10, 500), 2f)
        assertEquals(0f, negative.width, delta)
        assertEquals(0f, negative.height, delta)
    }

    @Test
    fun resolve_fallsBackToSquareForBadAspect() {
        val square = OverlayMath.resolve(layer(widthRatio = 0.5f), ImgSize(1000, 800), 0f)
        assertEquals(square.width, square.height, delta)

        val nan = OverlayMath.resolve(layer(widthRatio = 0.5f), ImgSize(1000, 800), Float.NaN)
        assertEquals(nan.width, nan.height, delta)
    }

    @Test
    fun resolve_treatsNaNWidthRatioAsZeroWithoutThrowing() {
        val placement = OverlayMath.resolve(layer(widthRatio = Float.NaN), ImgSize(1000, 800), 2f)
        assertEquals(0f, placement.width, delta)
        assertEquals(0f, placement.height, delta)
    }

    // ---------- 宽高比分组 ----------

    @Test
    fun groupByAspect_matchesSameRatioAcrossResolutions() {
        val groups = OverlayMath.groupByAspect(listOf(ImgSize(1920, 1080), ImgSize(3840, 2160)))
        assertEquals(0, groups.baseIndex)
        assertEquals(listOf(0, 1), groups.similar)
        assertTrue(groups.outliers.isEmpty())
    }

    @Test
    fun groupByAspect_splitsPortraitFromLandscape() {
        val groups = OverlayMath.groupByAspect(
            listOf(ImgSize(1920, 1080), ImgSize(1080, 1920), ImgSize(3000, 2000)),
        )
        assertEquals(listOf(0), groups.similar)
        assertEquals(listOf(1, 2), groups.outliers)
    }

    @Test
    fun groupByAspect_respectsTolerance() {
        // 1010x1000 与 1000x1000 的宽高比相对差约 1%，落在 2% 容差内、超出 0.5% 容差
        val sizes = listOf(ImgSize(1000, 1000), ImgSize(1010, 1000))
        assertEquals(listOf(0, 1), OverlayMath.groupByAspect(sizes, tolerance = 0.02f).similar)
        assertEquals(listOf(0), OverlayMath.groupByAspect(sizes, tolerance = 0.005f).similar)
    }

    @Test
    fun groupByAspect_handlesEmptyAndSingle() {
        val empty = OverlayMath.groupByAspect(emptyList())
        assertEquals(-1, empty.baseIndex)
        assertTrue(empty.similar.isEmpty())
        assertTrue(empty.outliers.isEmpty())

        val single = OverlayMath.groupByAspect(listOf(ImgSize(800, 600)))
        assertEquals(0, single.baseIndex)
        assertEquals(listOf(0), single.similar)
    }

    @Test
    fun groupByAspect_treatsZeroSizesAsOutliers() {
        val groups = OverlayMath.groupByAspect(listOf(ImgSize(1920, 1080), ImgSize(0, 0), ImgSize(1920, 1080)))
        assertEquals(listOf(0, 2), groups.similar)
        assertEquals(listOf(1), groups.outliers)
    }

    @Test
    fun groupByAspect_badBaseIndexOnlyKeepsBase() {
        val groups = OverlayMath.groupByAspect(listOf(ImgSize(0, 0), ImgSize(1920, 1080)))
        assertEquals(0, groups.baseIndex)
        assertEquals(listOf(0), groups.similar)
        assertEquals(listOf(1), groups.outliers)
    }
}
