package com.saki.videocut.enhance

import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * C2：PixelConvert.scaleRgb 的下采样抗混叠单测（纯 JVM）。
 *
 * 缩小（dstW <= srcW 且 dstH <= srcH）现在走面积平均（box），放大仍是改动前的双线性。
 * 这里用「精确面积平均」当参考（等价于先做理想低通再采样），量化新旧算法的混叠误差。
 */
class PixelConvertScaleTest {

    // ---------- 工具 ----------

    private fun scale(
        src: ByteArray,
        srcW: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int,
        scratch: PixelConvert.Scratch = PixelConvert.Scratch()
    ): ByteArray {
        val srcBuf = ByteBuffer.allocate(srcW * srcH * 3)
        srcBuf.put(src, 0, srcW * srcH * 3)
        val dstBuf = ByteBuffer.allocate(dstW * dstH * 3)
        PixelConvert.scaleRgb(srcBuf, srcW, srcH, dstBuf, dstW, dstH, scratch)
        val out = ByteArray(dstW * dstH * 3)
        dstBuf.get(out)
        return out
    }

    private fun checker(w: Int, h: Int, cell: Int): ByteArray {
        val s = ByteArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val v = if (((x / cell) + (y / cell)) % 2 == 1) 255 else 0
                val i = (y * w + x) * 3
                s[i] = v.toByte()
                s[i + 1] = v.toByte()
                s[i + 2] = v.toByte()
            }
        }
        return s
    }

    /** 斜纹：三个通道取不同图案，顺带验证三通道都被处理 */
    private fun diagonal(w: Int, h: Int, period: Int): ByteArray {
        val s = ByteArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val v = if (((x + y) % period) < period / 2) 255 else 0
                val i = (y * w + x) * 3
                s[i] = v.toByte()
                s[i + 1] = (255 - v).toByte()
                s[i + 2] = ((v + 128) % 256).toByte()
            }
        }
        return s
    }

    /** 只有一个像素是 255 的脉冲图，用来验证没有任何源像素被漏采 */
    private fun impulse(w: Int, h: Int, px: Int, py: Int): ByteArray {
        val s = ByteArray(w * h * 3)
        val i = (py * w + px) * 3
        s[i] = 255.toByte()
        s[i + 1] = 255.toByte()
        s[i + 2] = 255.toByte()
        return s
    }

    /**
     * 精确面积平均参考：目标像素覆盖 [x*srcW/dstW, (x+1)*srcW/dstW)，
     * 权重用整数算（min((x+1)*srcW,(i+1)*dstW) - max(x*srcW,i*dstW)），不丢精度。
     * 返回未取整的参考值与四舍五入后的整数参考值。
     */
    private fun exactArea(s: ByteArray, srcW: Int, srcH: Int, dstW: Int, dstH: Int): Pair<DoubleArray, IntArray> {
        val ref = DoubleArray(dstW * dstH * 3)
        val rounded = IntArray(dstW * dstH * 3)
        val d = srcW.toLong() * srcH.toLong()
        for (y in 0 until dstH) {
            for (x in 0 until dstW) {
                var sr = 0L
                var sg = 0L
                var sb = 0L
                for (j in 0 until srcH) {
                    val wy = minOf((y + 1).toLong() * srcH, (j + 1).toLong() * dstH) -
                        maxOf(y.toLong() * srcH, j.toLong() * dstH)
                    if (wy <= 0L) continue
                    for (i in 0 until srcW) {
                        val wx = minOf((x + 1).toLong() * srcW, (i + 1).toLong() * dstW) -
                            maxOf(x.toLong() * srcW, i.toLong() * dstW)
                        if (wx <= 0L) continue
                        val w = wx * wy
                        val si = (j * srcW + i) * 3
                        sr += w * (s[si].toInt() and 0xFF)
                        sg += w * (s[si + 1].toInt() and 0xFF)
                        sb += w * (s[si + 2].toInt() and 0xFF)
                    }
                }
                val di = (y * dstW + x) * 3
                ref[di] = sr.toDouble() / d
                ref[di + 1] = sg.toDouble() / d
                ref[di + 2] = sb.toDouble() / d
                rounded[di] = ((2L * sr + d) / (2L * d)).toInt()
                rounded[di + 1] = ((2L * sg + d) / (2L * d)).toInt()
                rounded[di + 2] = ((2L * sb + d) / (2L * d)).toInt()
            }
        }
        return Pair(ref, rounded)
    }

    /** 改动前的双线性（放大缩小都用），逐字照抄，用来对照混叠指标与放大分支的回归 */
    private fun legacyBilinear(s: ByteArray, srcW: Int, srcH: Int, dstW: Int, dstH: Int): ByteArray {
        val out = ByteArray(dstW * dstH * 3)
        val xRatio = srcW.toDouble() / dstW
        val yRatio = srcH.toDouble() / dstH
        val maxX = (srcW - 1).toDouble()
        val maxY = (srcH - 1).toDouble()
        for (y in 0 until dstH) {
            val sy = ((y + 0.5) * yRatio - 0.5).coerceIn(0.0, maxY)
            val y0 = sy.toInt()
            val y1 = minOf(y0 + 1, srcH - 1)
            val fy = (sy - y0).toFloat()
            for (x in 0 until dstW) {
                val sx = ((x + 0.5) * xRatio - 0.5).coerceIn(0.0, maxX)
                val x0 = sx.toInt()
                val x1 = minOf(x0 + 1, srcW - 1)
                val fx = (sx - x0).toFloat()
                val i00 = (y0 * srcW + x0) * 3
                val i01 = (y0 * srcW + x1) * 3
                val i10 = (y1 * srcW + x0) * 3
                val i11 = (y1 * srcW + x1) * 3
                val di = (y * dstW + x) * 3
                for (ch in 0..2) {
                    val p00 = s[i00 + ch].toInt() and 0xFF
                    val p01 = s[i01 + ch].toInt() and 0xFF
                    val p10 = s[i10 + ch].toInt() and 0xFF
                    val p11 = s[i11 + ch].toInt() and 0xFF
                    val top = p00 + (p01 - p00) * fx
                    val bottom = p10 + (p11 - p10) * fx
                    out[di + ch] = (top + (bottom - top) * fy + 0.5f).toInt().toByte()
                }
            }
        }
        return out
    }

    private class Err(val max: Double, val rms: Double)

    private fun errorOf(actual: ByteArray, ref: DoubleArray): Err {
        var max = 0.0
        var sum = 0.0
        for (i in actual.indices) {
            val d = Math.abs((actual[i].toInt() and 0xFF) - ref[i])
            if (d > max) max = d
            sum += d * d
        }
        return Err(max, Math.sqrt(sum / actual.size))
    }

    private fun maxDiffToInt(actual: ByteArray, ref: IntArray): Int {
        var max = 0
        for (i in actual.indices) {
            val d = Math.abs((actual[i].toInt() and 0xFF) - ref[i])
            if (d > max) max = d
        }
        return max
    }

    private fun mean(s: ByteArray): Double {
        var sum = 0L
        for (b in s) sum += (b.toInt() and 0xFF)
        return sum.toDouble() / s.size
    }

    private fun assertBytesEqual(tag: String, expected: ByteArray, actual: ByteArray) {
        assertEquals(tag + " 长度", expected.size, actual.size)
        for (i in expected.indices) {
            if (expected[i] != actual[i]) {
                fail(tag + " 第 " + i + " 字节不一致：期望 " + (expected[i].toInt() and 0xFF) +
                    " 实际 " + (actual[i].toInt() and 0xFF))
            }
        }
    }

    // ---------- ① 非整数比例（1.5x 的 4x→1.5x 就是 2.667）抗混叠 ----------

    @Test
    fun nonIntegerRatioCheckerAliasingIsFixed() {
        val src = checker(8, 8, 1)
        val ref = exactArea(src, 8, 8, 3, 3).first
        val newErr = errorOf(scale(src, 8, 8, 3, 3), ref)
        val oldErr = errorOf(legacyBilinear(src, 8, 8, 3, 3), ref)
        assertTrue("新算法最大误差 " + newErr.max, newErr.max <= 1.0)
        assertTrue("新算法 RMS " + newErr.rms, newErr.rms <= 1.0)
        assertTrue("旧双线性应当明显混叠，实际最大误差 " + oldErr.max, oldErr.max >= 20.0)
        assertTrue("新算法应至少好一个数量级", newErr.max * 10.0 <= oldErr.max)
    }

    @Test
    fun nonIntegerRatioCoarseCheckerAliasingIsFixed() {
        val src = checker(8, 8, 2)
        val ref = exactArea(src, 8, 8, 3, 3).first
        val newErr = errorOf(scale(src, 8, 8, 3, 3), ref)
        val oldErr = errorOf(legacyBilinear(src, 8, 8, 3, 3), ref)
        assertTrue("新算法最大误差 " + newErr.max, newErr.max <= 1.0)
        assertTrue("旧双线性应当明显混叠，实际最大误差 " + oldErr.max, oldErr.max >= 20.0)
        assertTrue("新算法应至少好一个数量级", newErr.max * 10.0 <= oldErr.max)
    }

    @Test
    fun nonIntegerRatioDiagonalAliasingIsFixed() {
        val src = diagonal(8, 8, 2)
        val ref = exactArea(src, 8, 8, 3, 3).first
        val newErr = errorOf(scale(src, 8, 8, 3, 3), ref)
        val oldErr = errorOf(legacyBilinear(src, 8, 8, 3, 3), ref)
        assertTrue("新算法最大误差 " + newErr.max, newErr.max <= 1.0)
        assertTrue("旧双线性应当明显混叠，实际最大误差 " + oldErr.max, oldErr.max >= 20.0)
        assertTrue("新算法应至少好一个数量级", newErr.max * 10.0 <= oldErr.max)
    }

    @Test
    fun nonIntegerRatioWideDiagonalAliasingIsFixed() {
        val src = diagonal(8, 8, 4)
        val ref = exactArea(src, 8, 8, 3, 3).first
        val newErr = errorOf(scale(src, 8, 8, 3, 3), ref)
        val oldErr = errorOf(legacyBilinear(src, 8, 8, 3, 3), ref)
        assertTrue("新算法最大误差 " + newErr.max, newErr.max <= 1.0)
        assertTrue("旧双线性应当明显混叠，实际最大误差 " + oldErr.max, oldErr.max >= 20.0)
        assertTrue("新算法应至少好一个数量级", newErr.max * 10.0 <= oldErr.max)
    }

    @Test
    fun ratio2Point4CheckerAliasingIsFixed() {
        val src = checker(12, 12, 1)
        val ref = exactArea(src, 12, 12, 5, 5).first
        val newErr = errorOf(scale(src, 12, 12, 5, 5), ref)
        val oldErr = errorOf(legacyBilinear(src, 12, 12, 5, 5), ref)
        assertTrue("新算法最大误差 " + newErr.max, newErr.max <= 1.0)
        assertTrue("旧双线性应当明显混叠，实际最大误差 " + oldErr.max, oldErr.max >= 20.0)
        assertTrue("新算法应至少好一个数量级", newErr.max * 10.0 <= oldErr.max)
    }

    @Test
    fun ratio2Point4DiagonalAliasingIsFixed() {
        val src = diagonal(12, 12, 4)
        val ref = exactArea(src, 12, 12, 5, 5).first
        val newErr = errorOf(scale(src, 12, 12, 5, 5), ref)
        val oldErr = errorOf(legacyBilinear(src, 12, 12, 5, 5), ref)
        assertTrue("新算法最大误差 " + newErr.max, newErr.max <= 1.0)
        assertTrue("旧双线性应当明显混叠，实际最大误差 " + oldErr.max, oldErr.max >= 20.0)
        assertTrue("新算法应至少好一个数量级", newErr.max * 10.0 <= oldErr.max)
    }

    @Test
    fun biggerNonIntegerRatiosAlsoBeatLegacy() {
        val shapes = arrayOf(
            intArrayOf(16, 16, 6, 6),
            intArrayOf(24, 24, 9, 9),
            intArrayOf(40, 24, 15, 9)
        )
        for (shape in shapes) {
            val srcW = shape[0]
            val srcH = shape[1]
            val dstW = shape[2]
            val dstH = shape[3]
            val src = checker(srcW, srcH, 1)
            val ref = exactArea(src, srcW, srcH, dstW, dstH).first
            val newErr = errorOf(scale(src, srcW, srcH, dstW, dstH), ref)
            val oldErr = errorOf(legacyBilinear(src, srcW, srcH, dstW, dstH), ref)
            val tag = "${srcW}x${srcH}->${dstW}x${dstH}"
            assertTrue(tag + " 新算法最大误差 " + newErr.max, newErr.max <= 1.0)
            assertTrue(tag + " 旧双线性最大误差 " + oldErr.max, oldErr.max >= 20.0)
            assertTrue(tag + " 新算法应至少好一个数量级", newErr.max * 10.0 <= oldErr.max)
        }
    }

    /** 低频图案本来就不混叠，新算法不能比旧算法差 */
    @Test
    fun lowFrequencyPatternDoesNotRegress() {
        val src = checker(8, 8, 4)
        val ref = exactArea(src, 8, 8, 3, 3).first
        val newErr = errorOf(scale(src, 8, 8, 3, 3), ref)
        val oldErr = errorOf(legacyBilinear(src, 8, 8, 3, 3), ref)
        assertTrue("旧算法在这张图上本来就准（" + oldErr.max + "）", oldErr.max <= 1.0)
        assertTrue("新算法最大误差 " + newErr.max, newErr.max <= 1.0)
        assertTrue("新算法 RMS " + newErr.rms + " 不应劣于旧算法 " + oldErr.rms, newErr.rms <= oldErr.rms + 0.5)
    }

    /** 新算法与「精确面积平均四舍五入」最多只差 1（.5 边界取整差异） */
    @Test
    fun boxMatchesRoundedExactAreaAverageWithinOne() {
        val cases = arrayOf(
            intArrayOf(8, 8, 3, 3),
            intArrayOf(12, 12, 5, 5),
            intArrayOf(16, 16, 6, 6),
            intArrayOf(24, 24, 9, 9),
            intArrayOf(40, 24, 15, 9)
        )
        for (c in cases) {
            for (src in arrayOf(checker(c[0], c[1], 1), checker(c[0], c[1], 2), diagonal(c[0], c[1], 4))) {
                val rounded = exactArea(src, c[0], c[1], c[2], c[3]).second
                val diff = maxDiffToInt(scale(src, c[0], c[1], c[2], c[3]), rounded)
                assertTrue("${c[0]}x${c[1]}->${c[2]}x${c[3]}" + " 最大差 " + diff, diff <= 1)
            }
        }
    }

    /** 面积平均不漏采：整幅图的平均亮度必须守恒（双线性做不到） */
    @Test
    fun downscaleConservesMeanBrightness() {
        val shapes = arrayOf(
            intArrayOf(8, 8, 3, 3),
            intArrayOf(12, 12, 5, 5),
            intArrayOf(16, 16, 6, 6)
        )
        for (shape in shapes) {
            for (src in arrayOf(
                checker(shape[0], shape[1], 1),
                diagonal(shape[0], shape[1], 2),
                impulse(shape[0], shape[1], shape[0] - 1, shape[1] - 1)
            )) {
                val out = scale(src, shape[0], shape[1], shape[2], shape[3])
                val delta = Math.abs(mean(out) - mean(src))
                assertTrue(
                    "${shape[0]}x${shape[1]}->${shape[2]}x${shape[3]}" + " 平均亮度偏差 " + delta,
                    delta <= 1.0
                )
            }
        }
    }

    // ---------- ② 2.0x 必须逐像素等价 2×2 均值 ----------

    private fun twoByTwoMean(s: ByteArray, srcW: Int, dstW: Int, dstH: Int): ByteArray {
        val out = ByteArray(dstW * dstH * 3)
        for (y in 0 until dstH) {
            for (x in 0 until dstW) {
                for (ch in 0..2) {
                    val a = s[((2 * y) * srcW + 2 * x) * 3 + ch].toInt() and 0xFF
                    val b = s[((2 * y) * srcW + 2 * x + 1) * 3 + ch].toInt() and 0xFF
                    val c = s[((2 * y + 1) * srcW + 2 * x) * 3 + ch].toInt() and 0xFF
                    val d = s[((2 * y + 1) * srcW + 2 * x + 1) * 3 + ch].toInt() and 0xFF
                    out[(y * dstW + x) * 3 + ch] = ((a + b + c + d + 2) shr 2).toByte()
                }
            }
        }
        return out
    }

    @Test
    fun twoPointZeroIsExactlyTwoByTwoMean() {
        val shapes = arrayOf(
            intArrayOf(2, 2, 1, 1),
            intArrayOf(4, 4, 2, 2),
            intArrayOf(8, 8, 4, 4),
            intArrayOf(16, 8, 8, 4),
            intArrayOf(6, 4, 3, 2)
        )
        for (shape in shapes) {
            val src = diagonal(shape[0], shape[1], 2)
            val expected = twoByTwoMean(src, shape[0], shape[2], shape[3])
            val actual = scale(src, shape[0], shape[1], shape[2], shape[3])
            assertBytesEqual("${shape[0]}x${shape[1]}->${shape[2]}x${shape[3]}", expected, actual)
        }
    }

    @Test
    fun twoPointZeroIsTwoByTwoMeanForManySizes() {
        for (t in 0 until 200) {
            val dstW = 1 + (t % 7)
            val dstH = 1 + (t % 5)
            val srcW = dstW * 2
            val srcH = dstH * 2
            val src = ByteArray(srcW * srcH * 3)
            for (i in src.indices) src[i] = ((i * 37 + t * 11) % 256).toByte()
            val expected = twoByTwoMean(src, srcW, dstW, dstH)
            val actual = scale(src, srcW, srcH, dstW, dstH)
            assertBytesEqual("t=" + t + " " + "${srcW}x${srcH}->${dstW}x${dstH}", expected, actual)
        }
    }

    // ---------- ③ 放大分支与改动前逐像素一致 ----------

    @Test
    fun upscaleMatchesLegacyBilinear() {
        val src = diagonal(3, 5, 2)
        val expected = legacyBilinear(src, 3, 5, 7, 11)
        val actual = scale(src, 3, 5, 7, 11)
        assertBytesEqual("3x5->7x11", expected, actual)
    }

    @Test
    fun upscaleMatchesLegacyBilinearForDegenerateSources() {
        val cases = arrayOf(
            intArrayOf(1, 1, 3, 3),
            intArrayOf(8, 1, 16, 1),
            intArrayOf(1, 8, 1, 16),
            intArrayOf(2, 2, 9, 4)
        )
        for (c in cases) {
            val src = diagonal(c[0], c[1], 2)
            val expected = legacyBilinear(src, c[0], c[1], c[2], c[3])
            val actual = scale(src, c[0], c[1], c[2], c[3])
            assertBytesEqual("${c[0]}x${c[1]}->${c[2]}x${c[3]}", expected, actual)
        }
    }

    /** 只有一轴变大时仍走双线性（保持改动前的像素结果） */
    @Test
    fun mixedAxisKeepsLegacyBilinear() {
        val cases = arrayOf(
            intArrayOf(4, 4, 5, 2),
            intArrayOf(4, 4, 2, 5),
            intArrayOf(3, 3, 7, 2)
        )
        for (c in cases) {
            val src = diagonal(c[0], c[1], 2)
            val expected = legacyBilinear(src, c[0], c[1], c[2], c[3])
            val actual = scale(src, c[0], c[1], c[2], c[3])
            assertBytesEqual("${c[0]}x${c[1]}->${c[2]}x${c[3]}", expected, actual)
        }
    }

    // ---------- ④ 边界 ----------

    @Test
    fun sameSizeGoesThroughCopy() {
        val src = diagonal(4, 3, 2)
        val out = scale(src, 4, 3, 4, 3)
        assertBytesEqual("4x3->4x3", src, out)
        val one = diagonal(1, 1, 2)
        assertBytesEqual("1x1->1x1", one, scale(one, 1, 1, 1, 1))
    }

    @Test
    fun singleAxisDownscaleUsesAreaAverage() {
        val cases = arrayOf(
            intArrayOf(4, 4, 4, 2),
            intArrayOf(4, 4, 2, 4),
            intArrayOf(8, 1, 3, 1),
            intArrayOf(1, 8, 1, 3)
        )
        for (c in cases) {
            val src = diagonal(c[0], c[1], 2)
            val rounded = exactArea(src, c[0], c[1], c[2], c[3]).second
            val diff = maxDiffToInt(scale(src, c[0], c[1], c[2], c[3]), rounded)
            assertTrue("${c[0]}x${c[1]}->${c[2]}x${c[3]}" + " 最大差 " + diff, diff <= 1)
        }
    }

    @Test
    fun singlePixelSources() {
        // 1x1 源只能原样拷贝
        val one = byteArrayOf(10, 20, 30)
        assertBytesEqual("1x1->1x1", one, scale(one, 1, 1, 1, 1))
        // 2x1 / 1x2 缩到 1x1 就是两像素平均
        val row = byteArrayOf(0, 0, 0, 255.toByte(), 255.toByte(), 255.toByte())
        val col = byteArrayOf(0, 0, 0, 255.toByte(), 255.toByte(), 255.toByte())
        val rowOut = scale(row, 2, 1, 1, 1)
        val colOut = scale(col, 1, 2, 1, 1)
        for (ch in 0..2) {
            assertEquals("2x1->1x1 ch=" + ch, 128, rowOut[ch].toInt() and 0xFF)
            assertEquals("1x2->1x1 ch=" + ch, 128, colOut[ch].toInt() and 0xFF)
        }
    }

    @Test
    fun wholeImageAverageForOneByOneTarget() {
        val src = diagonal(8, 8, 2)
        val rounded = exactArea(src, 8, 8, 1, 1).second
        val out = scale(src, 8, 8, 1, 1)
        assertEquals(3, out.size)
        for (ch in 0..2) {
            val diff = Math.abs((out[ch].toInt() and 0xFF) - rounded[ch])
            assertTrue("ch=" + ch + " 差 " + diff, diff <= 1)
        }
    }

    @Test
    fun dstCapacityTooSmallThrows() {
        val src = checker(8, 8, 1)
        val srcBuf = ByteBuffer.allocate(src.size)
        srcBuf.put(src)
        val dst = ByteBuffer.allocate(3 * 3 * 3 - 1)
        try {
            PixelConvert.scaleRgb(srcBuf, 8, 8, dst, 3, 3, PixelConvert.Scratch())
            fail("目标缓冲区容量不足应当抛 EnhanceException")
        } catch (e: EnhanceException) {
            assertTrue(e.message + " 应包含容量提示", e.message!!.contains("帧缓冲区容量不足"))
        }
    }

    @Test
    fun srcCapacityTooSmallThrows() {
        val srcBuf = ByteBuffer.allocate(8 * 8 * 3 - 1)
        val dst = ByteBuffer.allocate(3 * 3 * 3)
        try {
            PixelConvert.scaleRgb(srcBuf, 8, 8, dst, 3, 3, PixelConvert.Scratch())
            fail("源缓冲区容量不足应当抛 EnhanceException")
        } catch (e: EnhanceException) {
            assertTrue(e.message + " 应包含容量提示", e.message!!.contains("帧缓冲区容量不足"))
        }
    }

    @Test
    fun copyCapacityTooSmallThrows() {
        val src = checker(4, 3, 1)
        val srcBuf = ByteBuffer.allocate(src.size)
        srcBuf.put(src)
        val dst = ByteBuffer.allocate(src.size - 1)
        try {
            PixelConvert.scaleRgb(srcBuf, 4, 3, dst, 4, 3, PixelConvert.Scratch())
            fail("同尺寸拷贝时目标容量不足应当抛 EnhanceException")
        } catch (e: EnhanceException) {
            assertTrue(e.message + " 应包含容量提示", e.message!!.contains("帧缓冲区容量不足"))
        }
    }

    @Test
    fun outputBufferPositionAndLimitAfterScale() {
        val src = checker(8, 8, 1)
        val srcBuf = ByteBuffer.allocate(src.size)
        srcBuf.put(src)
        val dstLen = 3 * 3 * 3
        val dst = ByteBuffer.allocate(dstLen + 64)
        PixelConvert.scaleRgb(srcBuf, 8, 8, dst, 3, 3, PixelConvert.Scratch())
        assertEquals("position", 0, dst.position())
        assertEquals("limit", dstLen, dst.limit())
    }

    @Test
    fun scratchReuseDoesNotChangeResult() {
        val src = diagonal(12, 12, 4)
        val fresh = scale(src, 12, 12, 5, 5)
        val shared = PixelConvert.Scratch()
        // 先用大尺寸把 scratch 撑大，再跑小尺寸，结果必须一致
        scale(checker(40, 24, 1), 40, 24, 15, 9, shared)
        val reused = scale(src, 12, 12, 5, 5, shared)
        assertBytesEqual("scratch 复用", fresh, reused)
    }
}
