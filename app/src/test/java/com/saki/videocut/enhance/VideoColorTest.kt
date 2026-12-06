package com.saki.videocut.enhance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C1：色彩元数据、量程判定与 HDR / 10-bit 拒绝的纯 JVM 单测。
 *
 * 全部走 [VideoColor] 的纯函数（Int / 可空 Int / 字符串入参），不碰 MediaFormat / MediaCodec，
 * 所以在 JVM 单测里可以直接跑。
 */
class VideoColorTest {

    // ---------- 编码器要写的色彩元数据 ----------

    @Test
    fun metadataForBt601WritesNtscLimitedSdr() {
        val m = VideoColor.metadataFor(PixelConvert.MATRIX_BT601)
        assertEquals(VideoColor.STANDARD_BT601_NTSC, m.standard)
        assertEquals(4, m.standard)
        assertEquals(VideoColor.RANGE_LIMITED, m.range)
        assertEquals(2, m.range)
        assertEquals(VideoColor.TRANSFER_SDR_VIDEO, m.transfer)
        assertEquals(3, m.transfer)
    }

    @Test
    fun metadataForBt709Writes709LimitedSdr() {
        val m = VideoColor.metadataFor(PixelConvert.MATRIX_BT709)
        assertEquals(VideoColor.STANDARD_BT709, m.standard)
        assertEquals(1, m.standard)
        assertEquals(VideoColor.RANGE_LIMITED, m.range)
        assertEquals(VideoColor.TRANSFER_SDR_VIDEO, m.transfer)
    }

    /** 编码器写的 standard 必须与 PixelConvert.matrixFor 实际选中的矩阵一致，否则播放器会按错的矩阵解读 */
    @Test
    fun metadataMatchesMatrixForForEveryStandard() {
        val heights = intArrayOf(144, 240, 360, 480, 576, 720, 1080, 2160)
        val standards = intArrayOf(0, 1, 2, 4, 5, 6, 7, 8)
        for (h in heights) {
            for (cs in standards) {
                val matrix = PixelConvert.matrixFor(h, cs)
                val expected = if (matrix == PixelConvert.MATRIX_BT601) 4 else 1
                val actual = VideoColor.metadataFor(matrix).standard
                assertEquals("height=" + h + " colorStandard=" + cs + " matrix=" + matrix, expected, actual)
            }
        }
    }

    @Test
    fun metadataAlwaysLimitedSdrWhateverTheMatrix() {
        for (matrix in intArrayOf(-1, 0, 1, 2, 7)) {
            val m = VideoColor.metadataFor(matrix)
            assertEquals("matrix=" + matrix, VideoColor.RANGE_LIMITED, m.range)
            assertEquals("matrix=" + matrix, VideoColor.TRANSFER_SDR_VIDEO, m.transfer)
        }
    }

    // ---------- 量程判定 ----------

    @Test
    fun isFullRangeOnlyWhenExplicitlyFull() {
        assertTrue(VideoColor.isFullRange(VideoColor.RANGE_FULL))
        assertTrue(VideoColor.isFullRange(1))
        assertFalse(VideoColor.isFullRange(VideoColor.RANGE_LIMITED))
        assertFalse(VideoColor.isFullRange(2))
        assertFalse("缺键一律按限幅", VideoColor.isFullRange(null))
        assertFalse(VideoColor.isFullRange(0))
        assertFalse(VideoColor.isFullRange(3))
    }

    // ---------- HDR / 10-bit 拒绝 ----------

    @Test
    fun inspectRejectsSt2084() {
        val v = VideoColor.inspect("video/hevc", 1, VideoColor.TRANSFER_ST2084, 1)
        assertTrue(v.rejected)
        assertEquals(VideoColor.REJECT_REASON, v.reason)
        assertTrue(v.detail.contains("ST2084"))
    }

    @Test
    fun inspectRejectsHlg() {
        val v = VideoColor.inspect("video/hevc", 1, VideoColor.TRANSFER_HLG, 1)
        assertTrue(v.rejected)
        assertEquals(VideoColor.REJECT_REASON, v.reason)
        assertTrue(v.detail.contains("HLG"))
    }

    @Test
    fun inspectRejectsBt2020() {
        val v = VideoColor.inspect("video/hevc", VideoColor.STANDARD_BT2020, VideoColor.TRANSFER_SDR_VIDEO, 1)
        assertTrue(v.rejected)
        assertEquals(VideoColor.REJECT_REASON, v.reason)
        assertTrue(v.detail.contains("BT.2020"))
    }

    @Test
    fun inspectRejectsHevcMain10() {
        val v = VideoColor.inspect("video/hevc", 1, 3, 2)
        assertTrue(v.rejected)
        assertEquals(VideoColor.REJECT_REASON, v.reason)
        assertTrue(v.detail.contains("10-bit"))
    }

    @Test
    fun inspectRejectsHevcHdr10AndHdr10Plus() {
        for (profile in intArrayOf(4096, 8192)) {
            for (mime in arrayOf("video/hevc", "video/hvc1", "video/hev1")) {
                val v = VideoColor.inspect(mime, 1, 3, profile)
                assertTrue("mime=" + mime + " profile=" + profile, v.rejected)
            }
        }
    }

    @Test
    fun inspectRejectsAvcHigh10() {
        assertTrue(VideoColor.inspect("video/avc", 1, 3, 16).rejected)
        assertTrue(VideoColor.inspect("video/avc", 1, 3, 4096).rejected)
    }

    @Test
    fun inspectRejectsVp9TenBitProfiles() {
        assertTrue(VideoColor.inspect("video/x-vnd.android.vp9", 1, 3, 2).rejected)
        assertTrue(VideoColor.inspect("video/vp9", 1, 3, 3).rejected)
    }

    @Test
    fun inspectRejectsAv1Main10() {
        assertTrue(VideoColor.inspect("video/av01", 1, 3, 2).rejected)
    }

    @Test
    fun inspectRejectsDolbyVisionByMimeEvenWithoutProfile() {
        val v = VideoColor.inspect("video/dolby-vision", null, null, null)
        assertTrue(v.rejected)
        assertEquals(VideoColor.REJECT_REASON, v.reason)
    }

    @Test
    fun inspectAllowsSdrEightBit() {
        // HEVC Main(1) / AVC High(8) / VP9 Profile0 / AV1 Main(1)，BT.709 + SDR 传递特性
        assertFalse(VideoColor.inspect("video/hevc", 1, 3, 1).rejected)
        assertFalse(VideoColor.inspect("video/avc", 4, 3, 8).rejected)
        assertFalse(VideoColor.inspect("video/x-vnd.android.vp9", 1, 3, 0).rejected)
        assertFalse(VideoColor.inspect("video/av01", 1, 3, 1).rejected)
        assertFalse(VideoColor.inspect("video/mp4v-es", null, null, null).rejected)
    }

    @Test
    fun inspectAllowsWhenFieldsMissing() {
        val v = VideoColor.inspect(null, null, null, null)
        assertFalse("字段缺失一律放行，不做猜测", v.rejected)
        assertEquals("", v.reason)
        assertEquals("", v.detail)
    }

    @Test
    fun rejectReasonIsTheUserFacingText() {
        assertEquals(
            "检测到 HDR / 10-bit 视频，当前版本只支持 SDR 8-bit，请先转成 SDR",
            VideoColor.REJECT_REASON
        )
        assertEquals(VideoColor.REJECT_REASON, VideoColor.inspect("video/hevc", 6, 6, 2).reason)
    }

    @Test
    fun inspectDetailListsEveryHit() {
        val v = VideoColor.inspect("video/hevc", VideoColor.STANDARD_BT2020, VideoColor.TRANSFER_ST2084, 2)
        assertTrue(v.rejected)
        assertTrue(v.detail.contains("transfer=ST2084(6)"))
        assertTrue(v.detail.contains("standard=BT.2020(6)"))
        assertTrue(v.detail.contains("profile=2(10-bit)"))
    }

    @Test
    fun tenBitProfileAllowsEightBitProfiles() {
        assertFalse(VideoColor.isTenBitProfile("video/hevc", 1))
        assertFalse(VideoColor.isTenBitProfile("video/avc", 8))
        assertFalse(VideoColor.isTenBitProfile("video/avc", 1))
        assertFalse(VideoColor.isTenBitProfile("video/x-vnd.android.vp9", 0))
        assertFalse(VideoColor.isTenBitProfile("video/av01", 1))
        assertFalse("未知 mime 不猜", VideoColor.isTenBitProfile("video/unknown", 2))
        assertFalse("mime 为 null 不猜", VideoColor.isTenBitProfile(null, 2))
    }

    @Test
    fun tenBitProfileIgnoresNullProfile() {
        assertFalse(VideoColor.isTenBitProfile("video/hevc", null))
        assertFalse(VideoColor.isTenBitProfile("video/avc", null))
    }

    // ---------- 单像素 YUV → RGB ----------

    /** 改动前 PixelConvert.yuv420ToRgb 里的内联公式，逐位照抄，用来锁住限幅路径不被改坏 */
    private fun legacyLimited(y: Int, u: Int, v: Int, matrix: Int): IntArray {
        val yv = y - 16
        val uv = u - 128
        val vv = v - 128
        val r: Int
        val g: Int
        val b: Int
        if (matrix == PixelConvert.MATRIX_BT709) {
            r = (1192 * yv + 1836 * vv + 512) shr 10
            g = (1192 * yv - 218 * uv - 546 * vv + 512) shr 10
            b = (1192 * yv + 2162 * uv + 512) shr 10
        } else {
            r = (1192 * yv + 1634 * vv + 512) shr 10
            g = (1192 * yv - 401 * uv - 833 * vv + 512) shr 10
            b = (1192 * yv + 2066 * uv + 512) shr 10
        }
        return intArrayOf(clamp(r), clamp(g), clamp(b))
    }

    private fun clamp(v: Int): Int = if (v < 0) 0 else if (v > 255) 255 else v

    private fun convert(y: Int, u: Int, v: Int, matrix: Int, fullRange: Boolean): IntArray {
        val out = IntArray(3)
        VideoColor.yuvToRgb(y, u, v, matrix, fullRange, out)
        return out
    }

    @Test
    fun yuvToRgbLimitedIsBitExactWithLegacyFormula() {
        val chroma = intArrayOf(0, 16, 64, 100, 128, 160, 200, 240, 255)
        for (matrix in intArrayOf(PixelConvert.MATRIX_BT601, PixelConvert.MATRIX_BT709)) {
            for (y in 0..255) {
                for (u in chroma) {
                    for (v in chroma) {
                        val expect = legacyLimited(y, u, v, matrix)
                        val actual = convert(y, u, v, matrix, false)
                        val tag = "matrix=" + matrix + " y=" + y + " u=" + u + " v=" + v
                        assertEquals(tag + " R", expect[0], actual[0])
                        assertEquals(tag + " G", expect[1], actual[1])
                        assertEquals(tag + " B", expect[2], actual[2])
                    }
                }
            }
        }
    }

    @Test
    fun yuvToRgbLimitedKnownValues() {
        // 黑 / 白 / 中灰
        assertArrayEqualsInt(intArrayOf(0, 0, 0), convert(16, 128, 128, PixelConvert.MATRIX_BT709, false))
        assertArrayEqualsInt(intArrayOf(255, 255, 255), convert(235, 128, 128, PixelConvert.MATRIX_BT709, false))
        assertArrayEqualsInt(intArrayOf(130, 130, 130), convert(128, 128, 128, PixelConvert.MATRIX_BT709, false))
        assertArrayEqualsInt(intArrayOf(130, 130, 130), convert(128, 128, 128, PixelConvert.MATRIX_BT601, false))
        // 偏色：709 与 601 系数不同，结果必须不同
        assertArrayEqualsInt(intArrayOf(188, 119, 71), convert(128, 100, 160, PixelConvert.MATRIX_BT709, false))
        assertArrayEqualsInt(intArrayOf(181, 115, 74), convert(128, 100, 160, PixelConvert.MATRIX_BT601, false))
    }

    @Test
    fun yuvToRgbFullRangeKnownValues() {
        // 全幅不做 16..235 收窄：Y 直接当亮度
        assertArrayEqualsInt(intArrayOf(0, 0, 0), convert(0, 128, 128, PixelConvert.MATRIX_BT709, true))
        assertArrayEqualsInt(intArrayOf(255, 255, 255), convert(255, 128, 128, PixelConvert.MATRIX_BT709, true))
        assertArrayEqualsInt(intArrayOf(128, 128, 128), convert(128, 128, 128, PixelConvert.MATRIX_BT709, true))
        assertArrayEqualsInt(intArrayOf(128, 128, 128), convert(128, 128, 128, PixelConvert.MATRIX_BT601, true))
        assertArrayEqualsInt(intArrayOf(178, 118, 76), convert(128, 100, 160, PixelConvert.MATRIX_BT709, true))
        assertArrayEqualsInt(intArrayOf(173, 115, 78), convert(128, 100, 160, PixelConvert.MATRIX_BT601, true))
    }

    @Test
    fun yuvToRgbClampsIntoByteRange() {
        for (matrix in intArrayOf(PixelConvert.MATRIX_BT601, PixelConvert.MATRIX_BT709)) {
            for (full in booleanArrayOf(false, true)) {
                var y = 0
                while (y <= 255) {
                    var u = 0
                    while (u <= 255) {
                        var v = 0
                        while (v <= 255) {
                            val px = convert(y, u, v, matrix, full)
                            for (ch in 0..2) {
                                val value = px[ch]
                                assertTrue(
                                    "matrix=" + matrix + " full=" + full + " y=" + y + " u=" + u + " v=" + v +
                                        " ch=" + ch + " 值=" + value,
                                    value in 0..255
                                )
                            }
                            v += 5
                        }
                        u += 5
                    }
                    y += 5
                }
            }
        }
    }

    @Test
    fun yuvToRgbFullRangeIsNotLimitedRange() {
        // 同一个 YUV，全幅与限幅必须给出不同结果（否则 range 判定等于没做）
        assertFalse(
            convert(128, 100, 160, PixelConvert.MATRIX_BT709, true)
                .contentEquals(convert(128, 100, 160, PixelConvert.MATRIX_BT709, false))
        )
        // 限幅下 Y=16 是黑；全幅下 Y=16 只是很暗的灰
        assertEquals(0, convert(16, 128, 128, PixelConvert.MATRIX_BT709, false)[0])
        assertEquals(16, convert(16, 128, 128, PixelConvert.MATRIX_BT709, true)[0])
    }

    private fun assertArrayEqualsInt(expected: IntArray, actual: IntArray) {
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) {
            assertEquals("index=" + i, expected[i], actual[i])
        }
    }
}
