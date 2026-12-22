package com.saki.videocut.enhance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 增强/补帧的内存预算守卫与 tile 划分纯函数单测（纯 JVM，不触碰 Android 与原生库）。
 * 这些函数决定「多大的视频允许增强」：预算守卫漏判会直接导致原生 4x 缓冲 OOM 崩进程。
 */
class EnhanceGuardTest {

    private val budget = ENHANCE_DEFAULT_BUDGET_BYTES
    private val usable = ENHANCE_DEFAULT_BUDGET_BYTES - ENHANCE_RESERVE_BYTES

    // ---------- 每像素字节数 ----------

    @Test
    fun upscaleBytesPerPixelMatchesFormula() {
        // 48（原生 4x u8 中间缓冲） + 6（源帧 rgb） + 12*scale^2（Kotlin 侧 up/work 缓冲）
        assertEquals(102L, upscaleBytesPerInputPixel(2f))
        assertEquals(81L, upscaleBytesPerInputPixel(1.5f))
        assertEquals(66L, upscaleBytesPerInputPixel(1f))
        assertEquals(66L, upscaleBytesPerInputPixel(0f))
        assertEquals(66L, upscaleBytesPerInputPixel(-2f))
    }

    @Test
    fun interpolateBytesPerPixelIsConstant() {
        assertEquals(57L, interpolateBytesPerInputPixel())
    }

    // ---------- maxSafeInputPixels ----------

    @Test
    fun maxSafeInputPixelsUsesBudgetMinusReserve() {
        assertEquals(usable / 102L, maxSafeInputPixels(2f, budget))
        assertEquals(usable / 81L, maxSafeInputPixels(1.5f, budget))
        assertEquals(3618615L, maxSafeInputPixels(2f, 384L * 1024L * 1024L))
    }

    @Test
    fun maxSafeInputPixelsIsZeroForInvalidBudget() {
        assertEquals(0L, maxSafeInputPixels(2f, 0L))
        assertEquals(0L, maxSafeInputPixels(2f, -1L))
        // 预算刚好被预留吃满
        assertEquals(0L, maxSafeInputPixels(2f, ENHANCE_RESERVE_BYTES))
        assertEquals(0L, maxSafeInputPixels(2f, ENHANCE_RESERVE_BYTES - 1L))
    }

    @Test
    fun maxSafeInputPixelsSmallBudget() {
        val oneMb = 1024L * 1024L
        assertEquals((oneMb) / 102L, maxSafeInputPixels(2f, ENHANCE_RESERVE_BYTES + oneMb))
    }

    @Test
    fun maxSafeInterpolatePixelsUsesBudgetMinusReserve() {
        assertEquals(usable / 57L, maxSafeInterpolatePixels(budget))
        assertEquals(6475416L, maxSafeInterpolatePixels(384L * 1024L * 1024L))
        assertEquals(0L, maxSafeInterpolatePixels(0L))
        assertEquals(0L, maxSafeInterpolatePixels(ENHANCE_RESERVE_BYTES))
    }

    // ---------- 峰值估算 ----------

    @Test
    fun peakBytesIncludeReserve() {
        assertEquals(2073600L * 102L + ENHANCE_RESERVE_BYTES, upscalePeakBytes(1920, 1080, 2f))
        assertEquals(245061632L, upscalePeakBytes(1920, 1080, 2f))
        assertEquals(2073600L * 57L + ENHANCE_RESERVE_BYTES, interpolatePeakBytes(1920, 1080))
        assertEquals(151749632L, interpolatePeakBytes(1920, 1080))
    }

    @Test
    fun peakBytesZeroForInvalidSize() {
        assertEquals(0L, upscalePeakBytes(0, 1080, 2f))
        assertEquals(0L, upscalePeakBytes(1920, 0, 2f))
        assertEquals(0L, upscalePeakBytes(-1, -1, 2f))
        assertEquals(0L, interpolatePeakBytes(0, 0))
    }

    // ---------- 预算判定 ----------

    @Test
    fun upscaleBudgetAcceptsUpTo1080p() {
        assertTrue(fitsUpscaleBudget(1280, 720, 2f, budget))
        assertTrue(fitsUpscaleBudget(1920, 1080, 2f, budget))
        assertTrue(fitsUpscaleBudget(1920, 1080, 1.5f, budget))
    }

    @Test
    fun upscaleBudgetRejects1440pAnd4k() {
        assertFalse(fitsUpscaleBudget(2560, 1440, 2f, budget))
        assertFalse(fitsUpscaleBudget(3840, 2160, 2f, budget))
        assertFalse(fitsUpscaleBudget(7680, 4320, 2f, budget))
    }

    @Test
    fun upscaleBudgetRejectsInvalidSize() {
        assertFalse(fitsUpscaleBudget(0, 1080, 2f, budget))
        assertFalse(fitsUpscaleBudget(1920, 0, 2f, budget))
        assertFalse(fitsUpscaleBudget(-1, -1, 2f, budget))
    }

    @Test
    fun interpolateBudgetAccepts1080pRejects4k() {
        assertTrue(fitsInterpolateBudget(1280, 720, budget))
        assertTrue(fitsInterpolateBudget(1920, 1080, budget))
        assertFalse(fitsInterpolateBudget(3840, 2160, budget))
        assertFalse(fitsInterpolateBudget(0, 0, budget))
    }

    @Test
    fun budgetBoundaryIsExact() {
        val pixels = maxSafeInputPixels(2f, budget)
        // 恰好等于上限：放行
        assertTrue(fitsUpscaleBudget(1000, (pixels / 1000L).toInt(), 2f, budget))
        // 超出 1 像素以上：拒绝
        assertFalse(fitsUpscaleBudget(1000, (pixels / 1000L).toInt() + 1000, 2f, budget))
    }

    // ---------- 输出分辨率上限（长边 / 短边） ----------

    @Test
    fun outputFrameLimitAcceptsPortraitAndLandscape4k() {
        // 1080x1920 ×1.5 = 1620x2880：竖屏 2.7K，通过
        assertTrue(fitsOutputFrameLimit(1620, 2880))
        // 1080x1920 ×2 = 2160x3840：竖屏 4K（长边 3840、短边 2160），与横屏 4K 同等放行
        assertTrue(fitsOutputFrameLimit(2160, 3840))
        // 横屏 4K 通过
        assertTrue(fitsOutputFrameLimit(3840, 2160))
        // 未超限的常见竖屏 / 横屏
        assertTrue(fitsOutputFrameLimit(1080, 1920))
        assertTrue(fitsOutputFrameLimit(1920, 1080))
    }

    @Test
    fun outputFrameLimitRejectsOverLongOrOverWide() {
        // 长边超过 3840
        assertFalse(fitsOutputFrameLimit(4096, 2160))
        assertFalse(fitsOutputFrameLimit(2160, 4096))
        assertFalse(fitsOutputFrameLimit(3841, 2160))
        assertFalse(fitsOutputFrameLimit(2160, 3841))
        // 短边超过 2160
        assertFalse(fitsOutputFrameLimit(3840, 2161))
        assertFalse(fitsOutputFrameLimit(2161, 3840))
        // 非法尺寸
        assertFalse(fitsOutputFrameLimit(0, 1080))
        assertFalse(fitsOutputFrameLimit(1080, 0))
        assertFalse(fitsOutputFrameLimit(-1, -1))
    }

    @Test
    fun outputFrameLimitMatchesWorkSizeOfUpscale() {
        // 与 workSize 的 round(v*scale) 偶数对齐结果一致：1080x1920 ×1.5 / ×2
        assertTrue(fitsOutputFrameLimit(1620, 2880)) // 1080*1.5 / 1920*1.5
        assertTrue(fitsOutputFrameLimit(2160, 3840)) // 1080*2 / 1920*2
        // 1080x1920 ×2.5 会到 2700x4800，应拒绝
        assertFalse(fitsOutputFrameLimit(2700, 4800))
    }

    // ---------- 奇数尺寸补齐 ----------

    @Test
    fun evenAlignRoundsOddDown() {
        assertEquals(1080, evenAlign(1081))
        assertEquals(1080, evenAlign(1080))
        assertEquals(720, evenAlign(721))
        assertEquals(2, evenAlign(3))
    }

    @Test
    fun evenAlignClampsTinyValues() {
        assertEquals(2, evenAlign(2))
        assertEquals(2, evenAlign(1))
        assertEquals(2, evenAlign(0))
        assertEquals(2, evenAlign(-4))
    }

    @Test
    fun alignEvenSizeFixesBothSides() {
        assertEquals(Pair(1920, 1080), alignEvenSize(1921, 1081))
        assertEquals(Pair(1920, 1080), alignEvenSize(1920, 1080))
        assertEquals(Pair(2, 2), alignEvenSize(1, 1))
    }

    // ---------- tile 划分 ----------

    @Test
    fun planTilesSplits1080pWithDefaultTile() {
        val plan = planTiles(1920, 1080)
        assertEquals(256, plan.tileW)
        assertEquals(256, plan.tileH)
        assertEquals(8, plan.cols)
        assertEquals(5, plan.rows)
        assertEquals(40, plan.count)
    }

    @Test
    fun planTilesSmallImageIsSingleTile() {
        val plan = planTiles(200, 100)
        assertEquals(200, plan.tileW)
        assertEquals(100, plan.tileH)
        assertEquals(1, plan.cols)
        assertEquals(1, plan.rows)
        assertEquals(1, plan.count)
    }

    @Test
    fun planTilesZeroOrNegativeMaxTileMeansWholeImage() {
        val zero = planTiles(1920, 1080, 0)
        assertEquals(1920, zero.tileW)
        assertEquals(1080, zero.tileH)
        assertEquals(1, zero.cols)
        assertEquals(1, zero.rows)
        val neg = planTiles(640, 480, -32)
        assertEquals(640, neg.tileW)
        assertEquals(480, neg.tileH)
        assertEquals(1, neg.cols)
        assertEquals(1, neg.rows)
    }

    @Test
    fun planTilesInvalidSizeFallsBackToOnePixel() {
        val plan = planTiles(0, 0)
        assertEquals(1, plan.tileW)
        assertEquals(1, plan.tileH)
        assertEquals(1, plan.cols)
        assertEquals(1, plan.rows)
    }

    @Test
    fun planTilesAlwaysCoversWholeImage() {
        val sizes = listOf(1 to 1, 257 to 257, 1000 to 1000, 1920 to 1080, 3840 to 2160)
        for ((w, h) in sizes) {
            for (tile in listOf(0, 64, 128, 256, 512)) {
                val plan = planTiles(w, h, tile)
                assertTrue("cols 覆盖不足 " + w + " tile=" + tile, plan.cols * plan.tileW >= w)
                assertTrue("rows 覆盖不足 " + h + " tile=" + tile, plan.rows * plan.tileH >= h)
                assertTrue(plan.tileW >= 1 && plan.tileH >= 1)
                if (tile > 0) {
                    assertTrue(plan.tileW <= tile && plan.tileH <= tile)
                }
            }
        }
    }

    // ---------- tile 建议 ----------

    @Test
    fun suggestTileNeverExceedsDefault() {
        assertEquals(ENHANCE_DEFAULT_TILE, suggestTileSize(1920, 1080, 2f, budget))
        assertEquals(ENHANCE_DEFAULT_TILE, suggestTileSize(1280, 720, 2f, budget))
    }

    @Test
    fun suggestTileFallsBackWhenBudgetExhausted() {
        assertEquals(ENHANCE_DEFAULT_TILE, suggestTileSize(3840, 2160, 2f, budget))
        assertEquals(ENHANCE_DEFAULT_TILE, suggestTileSize(1920, 1080, 2f, upscalePeakBytes(1920, 1080, 2f)))
        assertEquals(ENHANCE_DEFAULT_TILE, suggestTileSize(0, 0, 2f, budget))
    }

    @Test
    fun suggestTileShrinksUnderTightBudget() {
        // 剩余 480000 字节 → sqrt(480000/48)=100 → 100-2*16=68
        val tight = upscalePeakBytes(1280, 720, 2f) + 480000L
        assertEquals(68, suggestTileSize(1280, 720, 2f, tight))
    }

    @Test
    fun suggestTileAlwaysPositiveAndBounded() {
        val cases = listOf(
            Triple(1280, 720, 2f),
            Triple(1920, 1080, 2f),
            Triple(1920, 1080, 1.5f),
            Triple(2560, 1440, 2f)
        )
        for ((w, h, s) in cases) {
            for (extra in listOf(1L, 48L, 4800L, 480000L, 5L * 1024L * 1024L, 400L * 1024L * 1024L)) {
                val tile = suggestTileSize(w, h, s, upscalePeakBytes(w, h, s) + extra)
                assertTrue("tile 应为正数: " + tile, tile >= 1)
                assertTrue("tile 不应超过默认: " + tile, tile <= ENHANCE_DEFAULT_TILE)
            }
        }
    }
}
