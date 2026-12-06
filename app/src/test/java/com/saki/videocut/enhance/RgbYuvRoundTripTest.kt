package com.saki.videocut.enhance

import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * C1：RGB → NV12 → RGB 往返误差单测（纯 JVM）。
 *
 * 编码走 [PixelConvert.rgbToNv12]（限幅，NV12 半平面），解码走 [VideoColor.yuvToRgb]。
 * 这里验证三件事：
 * 1. 编码器写出的 YUV 确实是限幅量程（黑 16 白 235，中性色色度贴近 128）；
 * 2. 按同一矩阵、按限幅解码回来的纯色与灰阶，误差在容差内；
 * 3. 量程与矩阵参数确实生效（按全幅或另一矩阵解码同一份数据会明显偏色）。
 *
 * 纯色与灰阶都是 2x2 对齐的均匀块，色度 2x2 平均没有混叠，所以这里的误差只反映
 * 定点系数与量程的舍入，不含色度下采样损失。
 */
class RgbYuvRoundTripTest {

    // ---------- 工具 ----------

    private fun encode(
        src: ByteArray,
        w: Int,
        h: Int,
        matrix: Int,
        stride: Int = w,
        sliceHeight: Int = h
    ): ByteArray {
        val ySize = stride * sliceHeight
        val need = ySize + stride * ((h + 1) / 2)
        val srcBuf = ByteBuffer.allocate(w * h * 3)
        srcBuf.put(src)
        val dstBuf = ByteBuffer.allocate(need)
        PixelConvert.rgbToNv12(srcBuf, w, h, dstBuf, stride, sliceHeight, matrix, PixelConvert.Scratch())
        assertEquals("dst position 应归零", 0, dstBuf.position())
        assertEquals("dst limit 应等于数据长度", need, dstBuf.limit())
        val out = ByteArray(need)
        dstBuf.get(out)
        return out
    }

    private fun decode(
        nv12: ByteArray,
        w: Int,
        h: Int,
        matrix: Int,
        stride: Int = w,
        sliceHeight: Int = h,
        fullRange: Boolean = false
    ): ByteArray {
        val ySize = stride * sliceHeight
        val out = ByteArray(w * h * 3)
        val px = IntArray(3)
        for (r in 0 until h) {
            for (c in 0 until w) {
                val y = nv12[r * stride + c].toInt() and 0xFF
                val uvIdx = ySize + (r / 2) * stride + (c / 2) * 2
                val u = nv12[uvIdx].toInt() and 0xFF
                val v = nv12[uvIdx + 1].toInt() and 0xFF
                VideoColor.yuvToRgb(y, u, v, matrix, fullRange, px)
                val i = (r * w + c) * 3
                out[i] = px[0].toByte()
                out[i + 1] = px[1].toByte()
                out[i + 2] = px[2].toByte()
            }
        }
        return out
    }

    private fun solid(w: Int, h: Int, red: Int, green: Int, blue: Int): ByteArray {
        val s = ByteArray(w * h * 3)
        for (i in 0 until w * h) {
            s[i * 3] = red.toByte()
            s[i * 3 + 1] = green.toByte()
            s[i * 3 + 2] = blue.toByte()
        }
        return s
    }

    private fun maxDiff(a: ByteArray, b: ByteArray): Int {
        assertEquals(a.size, b.size)
        var worst = 0
        for (i in a.indices) {
            val d = Math.abs((a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF))
            if (d > worst) worst = d
        }
        return worst
    }

    private val pureColors = listOf(
        Triple(0, 0, 0),
        Triple(255, 255, 255),
        Triple(255, 0, 0),
        Triple(0, 255, 0),
        Triple(0, 0, 255),
        Triple(255, 255, 0),
        Triple(0, 255, 255),
        Triple(255, 0, 255),
        Triple(64, 64, 64),
        Triple(128, 128, 128),
        Triple(192, 192, 192)
    )

    // ---------- 纯色往返 ----------

    @Test
    fun pureColorsRoundTripBt709StaysWithinTolerance() {
        for ((red, green, blue) in pureColors) {
            val src = solid(4, 4, red, green, blue)
            val nv12 = encode(src, 4, 4, PixelConvert.MATRIX_BT709)
            val back = decode(nv12, 4, 4, PixelConvert.MATRIX_BT709)
            val err = maxDiff(src, back)
            val msg = "BT.709 纯色往返误差过大 rgb=" + red + "," + green + "," + blue + " err=" + err
            assertTrue(msg, err <= 4)
        }
    }

    @Test
    fun pureColorsRoundTripBt601StaysWithinTolerance() {
        for ((red, green, blue) in pureColors) {
            val src = solid(4, 4, red, green, blue)
            val nv12 = encode(src, 4, 4, PixelConvert.MATRIX_BT601)
            val back = decode(nv12, 4, 4, PixelConvert.MATRIX_BT601)
            val err = maxDiff(src, back)
            val msg = "BT.601 纯色往返误差过大 rgb=" + red + "," + green + "," + blue + " err=" + err
            assertTrue(msg, err <= 4)
        }
    }

    // ---------- 灰阶往返 ----------

    @Test
    fun grayRampRoundTripBt709StaysWithinToleranceAndKeepsOrder() {
        var prev = -1
        var srcSum = 0L
        var backSum = 0L
        for (v in 0..255) {
            val src = solid(2, 2, v, v, v)
            val nv12 = encode(src, 2, 2, PixelConvert.MATRIX_BT709)
            val back = decode(nv12, 2, 2, PixelConvert.MATRIX_BT709)
            val err = maxDiff(src, back)
            assertTrue("BT.709 灰阶往返误差过大 v=" + v + " err=" + err, err <= 4)
            val decoded = back[0].toInt() and 0xFF
            assertTrue("BT.709 灰阶解码应保持单调 v=" + v, decoded >= prev)
            prev = decoded
            srcSum += v
            backSum += decoded
        }
        val meanDiff = Math.abs(srcSum - backSum) / 256.0
        assertTrue("BT.709 灰阶平均亮度应基本不变 diff=" + meanDiff, meanDiff <= 1.5)
    }

    @Test
    fun grayRampRoundTripBt601StaysWithinToleranceAndKeepsOrder() {
        var prev = -1
        for (v in 0..255) {
            val src = solid(2, 2, v, v, v)
            val nv12 = encode(src, 2, 2, PixelConvert.MATRIX_BT601)
            val back = decode(nv12, 2, 2, PixelConvert.MATRIX_BT601)
            val err = maxDiff(src, back)
            assertTrue("BT.601 灰阶往返误差过大 v=" + v + " err=" + err, err <= 4)
            val decoded = back[0].toInt() and 0xFF
            assertTrue("BT.601 灰阶解码应保持单调 v=" + v, decoded >= prev)
            prev = decoded
        }
    }

    // ---------- 编码器写出的量程 ----------

    @Test
    fun encoderWritesLimitedRangeForBothMatrices() {
        for (matrix in intArrayOf(PixelConvert.MATRIX_BT709, PixelConvert.MATRIX_BT601)) {
            val black = encode(solid(2, 2, 0, 0, 0), 2, 2, matrix)
            assertEquals("黑电平应为 16", 16, black[0].toInt() and 0xFF)
            assertEquals("中性色 U 应为 128", 128, black[4].toInt() and 0xFF)
            assertEquals("中性色 V 应为 128", 128, black[5].toInt() and 0xFF)
            val white = encode(solid(2, 2, 255, 255, 255), 2, 2, matrix)
            assertEquals("白电平应为 235", 235, white[0].toInt() and 0xFF)
            for (v in intArrayOf(32, 64, 96, 128, 160, 192, 224)) {
                val g = encode(solid(2, 2, v, v, v), 2, 2, matrix)
                val y = g[0].toInt() and 0xFF
                val u = g[4].toInt() and 0xFF
                val vv = g[5].toInt() and 0xFF
                assertTrue("灰阶 Y 应落在 16..235 v=" + v + " y=" + y, y in 16..235)
                assertTrue("灰阶 U 应贴近 128 v=" + v + " u=" + u, Math.abs(u - 128) <= 2)
                assertTrue("灰阶 V 应贴近 128 v=" + v + " v=" + vv, Math.abs(vv - 128) <= 2)
            }
        }
    }

    @Test
    fun limitedDataDecodedAsFullRangeIsClearlyOff() {
        val src = solid(2, 2, 255, 255, 255)
        val nv12 = encode(src, 2, 2, PixelConvert.MATRIX_BT709)
        val asLimited = maxDiff(src, decode(nv12, 2, 2, PixelConvert.MATRIX_BT709, fullRange = false))
        val asFull = maxDiff(src, decode(nv12, 2, 2, PixelConvert.MATRIX_BT709, fullRange = true))
        assertTrue("按限幅解码应还原白色 err=" + asLimited, asLimited <= 4)
        assertTrue("限幅数据按全幅解码应明显偏色 err=" + asFull, asFull >= 10)
    }

    @Test
    fun wrongMatrixDecodeIsWorseThanMatchingMatrix() {
        val src = solid(2, 2, 255, 0, 0)
        val nv12 = encode(src, 2, 2, PixelConvert.MATRIX_BT709)
        val same = maxDiff(src, decode(nv12, 2, 2, PixelConvert.MATRIX_BT709))
        val other = maxDiff(src, decode(nv12, 2, 2, PixelConvert.MATRIX_BT601))
        assertTrue("同矩阵解码应还原红色 err=" + same, same <= 4)
        assertTrue("换矩阵解码应更差 other=" + other + " same=" + same, other > same)
        assertNotEquals(
            "两种矩阵的亮度应不同",
            encode(src, 2, 2, PixelConvert.MATRIX_BT709)[0].toInt() and 0xFF,
            encode(src, 2, 2, PixelConvert.MATRIX_BT601)[0].toInt() and 0xFF
        )
    }

    // ---------- 带填充的 stride 与奇数尺寸 ----------

    @Test
    fun paddedStrideAndSliceHeightLayoutRoundTrips() {
        val w = 6
        val h = 4
        val stride = 16
        val sliceHeight = 8
        val src = solid(w, h, 200, 120, 40)
        val nv12 = encode(src, w, h, PixelConvert.MATRIX_BT709, stride, sliceHeight)
        assertEquals("NV12 长度应为 ySize + stride * ceil(h/2)", stride * sliceHeight + stride * 2, nv12.size)
        val back = decode(nv12, w, h, PixelConvert.MATRIX_BT709, stride, sliceHeight)
        val err = maxDiff(src, back)
        assertTrue("带填充的布局往返误差过大 err=" + err, err <= 4)
    }

    @Test
    fun oddDimensionsRoundTripWithinTolerance() {
        val w = 5
        val h = 3
        val stride = 6
        val sliceHeight = 4
        val src = solid(w, h, 90, 200, 150)
        for (matrix in intArrayOf(PixelConvert.MATRIX_BT709, PixelConvert.MATRIX_BT601)) {
            val nv12 = encode(src, w, h, matrix, stride, sliceHeight)
            val back = decode(nv12, w, h, matrix, stride, sliceHeight)
            val err = maxDiff(src, back)
            assertTrue("奇数尺寸往返误差过大 matrix=" + matrix + " err=" + err, err <= 4)
        }
    }

    @Test
    fun encoderRejectsOddStride() {
        val src = solid(5, 3, 90, 200, 150)
        try {
            encode(src, 5, 3, PixelConvert.MATRIX_BT709, stride = 5, sliceHeight = 3)
            fail("奇数 stride 应抛 EnhanceException")
        } catch (e: EnhanceException) {
            assertTrue("异常文案应说明 stride 无效：" + e.message, e.message!!.contains("stride"))
        }
    }

    @Test
    fun encoderRejectsStrideSmallerThanWidth() {
        val src = solid(6, 4, 10, 20, 30)
        try {
            encode(src, 6, 4, PixelConvert.MATRIX_BT709, stride = 4, sliceHeight = 4)
            fail("stride 小于宽度应抛 EnhanceException")
        } catch (e: EnhanceException) {
            assertTrue("异常文案应说明 stride 无效：" + e.message, e.message!!.contains("stride"))
        }
    }

    @Test
    fun blockAlignedColorPairsKeepBothBlocksAfterRoundTrip() {
        // 2x2 对齐的两块颜色：色度按 2x2 平均，两块各自不串色
        val w = 4
        val h = 2
        val src = ByteArray(w * h * 3)
        for (r in 0 until h) {
            for (c in 0 until w) {
                val i = (r * w + c) * 3
                if (c < 2) {
                    src[i] = 255.toByte()
                    src[i + 1] = 0
                    src[i + 2] = 0
                } else {
                    src[i] = 0
                    src[i + 1] = 0
                    src[i + 2] = 255.toByte()
                }
            }
        }
        val nv12 = encode(src, w, h, PixelConvert.MATRIX_BT709)
        val back = decode(nv12, w, h, PixelConvert.MATRIX_BT709)
        val err = maxDiff(src, back)
        assertTrue("2x2 对齐色块往返误差过大 err=" + err, err <= 4)
    }

    // ---------- 编码输入缓冲区保护 ----------

    @Test
    fun encoderRejectsTooSmallDestinationBuffer() {
        val w = 4
        val h = 4
        val srcBuf = ByteBuffer.allocate(w * h * 3)
        srcBuf.put(solid(w, h, 10, 20, 30))
        val tiny = ByteBuffer.allocate(8)
        try {
            PixelConvert.rgbToNv12(srcBuf, w, h, tiny, w, h, PixelConvert.MATRIX_BT709, PixelConvert.Scratch())
            fail("目标缓冲区过小时应抛 EnhanceException")
        } catch (e: EnhanceException) {
            assertTrue("异常文案应说明容量不足：" + e.message, e.message!!.contains("缓冲区"))
        }
    }
}
