// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 saki-LinkDeck contributors
package com.saki.videocut.photo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [ExifGeometry] 的纯 JVM 单测：八种 EXIF 方向 + 异常输入。 */
class ExifGeometryTest {

    @Test
    fun effectiveSize_keepsAxesForNonRotatingOrientations() {
        for (orientation in listOf(1, 2, 3, 4)) {
            val size = ExifGeometry.effectiveSize(4000, 3000, orientation)
            assertEquals(4000, size.width)
            assertEquals(3000, size.height)
            assertFalse(ExifGeometry.swapsAxes(orientation))
        }
    }

    @Test
    fun effectiveSize_swapsAxesForRotatingOrientations() {
        for (orientation in listOf(5, 6, 7, 8)) {
            val size = ExifGeometry.effectiveSize(4000, 3000, orientation)
            assertEquals(3000, size.width)
            assertEquals(4000, size.height)
            assertTrue(ExifGeometry.swapsAxes(orientation))
        }
    }

    @Test
    fun effectiveSize_portraitPhotoBecomesLandscape() {
        // 手机竖拍：像素 3000x4000 + Orientation 6，实际显示是 4000x3000
        val size = ExifGeometry.effectiveSize(3000, 4000, ExifGeometry.ORIENTATION_ROTATE_90)
        assertEquals(4000, size.width)
        assertEquals(3000, size.height)
        assertTrue(size.isValid)
    }

    @Test
    fun effectiveSize_treatsUndefinedAsNormal() {
        assertEquals(ImgSize(800, 600), ExifGeometry.effectiveSize(800, 600, ExifGeometry.ORIENTATION_UNDEFINED))
        assertEquals(ImgSize(800, 600), ExifGeometry.effectiveSize(800, 600, 9))
        assertEquals(ImgSize(800, 600), ExifGeometry.effectiveSize(800, 600, -3))
    }

    @Test
    fun effectiveSize_returnsZeroForInvalidRawSize() {
        assertEquals(ImgSize(0, 0), ExifGeometry.effectiveSize(0, 3000, 1))
        assertEquals(ImgSize(0, 0), ExifGeometry.effectiveSize(4000, 0, 6))
        assertEquals(ImgSize(0, 0), ExifGeometry.effectiveSize(-4000, -3000, 1))
    }

    @Test
    fun normalizeOrientation_clampsIllegalValues() {
        assertEquals(1, ExifGeometry.normalizeOrientation(0))
        assertEquals(1, ExifGeometry.normalizeOrientation(42))
        assertEquals(6, ExifGeometry.normalizeOrientation(6))
    }

    @Test
    fun effectiveSize_isIdempotentForSquare() {
        assertEquals(ImgSize(2000, 2000), ExifGeometry.effectiveSize(2000, 2000, 6))
    }
}
