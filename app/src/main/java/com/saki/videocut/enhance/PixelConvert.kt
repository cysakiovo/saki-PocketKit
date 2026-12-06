package com.saki.videocut.enhance

import android.media.Image
import java.nio.ByteBuffer

// android.media.ImageFormat.YUV_420_888 的常量值。
// 部分 SDK 的 android.jar 不含 android.media.ImageFormat 类，这里直接用字面量，避免编译依赖。
private const val FORMAT_YUV_420_888 = 35

/**
 * 纯 Kotlin 的像素转换，不依赖第三方库。
 *
 * 约定：
 * - RGB888 帧是 direct ByteBuffer，行优先，每像素 3 字节（R、G、B），容量不小于 w*h*3。
 * - 所有函数都不分配帧缓冲，临时数组放在 [Scratch] 里复用。
 * - 写入 dst 后把 position 置 0、limit 置为数据长度，原生层可以直接取地址。
 * - YUV 的矩阵与量程由调用方指定：默认限幅（16..235 / 16..240），
 *   全幅（0..255）由 [VideoColor.isFullRange] 判定后传 fullRange = true。
 */
object PixelConvert {

    /** BT.601 限幅 */
    const val MATRIX_BT601 = 0

    /** BT.709 限幅 */
    const val MATRIX_BT709 = 1

    /** 复用的临时数组，避免每帧分配 */
    class Scratch {
        internal var y = ByteArray(0)
        internal var u = ByteArray(0)
        internal var v = ByteArray(0)
        internal var row = ByteArray(0)
        internal var rgb = ByteArray(0)
        internal var rgb2 = ByteArray(0)

        // 面积平均下采样用的每轴权重（box），同样只增不减
        internal var boxStart = IntArray(0)
        internal var boxCount = IntArray(0)
        internal var boxWeight = DoubleArray(0)
        internal var boxRowWeight = DoubleArray(0)

        internal fun ensurePlanes(ySize: Int, uvSize: Int, rowSize: Int) {
            if (y.size < ySize) y = ByteArray(ySize)
            if (u.size < uvSize) u = ByteArray(uvSize)
            if (v.size < uvSize) v = ByteArray(uvSize)
            if (row.size < rowSize) row = ByteArray(rowSize)
        }

        internal fun ensureRgb(size: Int) {
            if (rgb.size < size) rgb = ByteArray(size)
        }

        internal fun ensureRgb2(size: Int) {
            if (rgb2.size < size) rgb2 = ByteArray(size)
        }

        internal fun ensureBox(colCount: Int, colWeightSize: Int, rowWeightSize: Int) {
            if (boxStart.size < colCount) boxStart = IntArray(colCount)
            if (boxCount.size < colCount) boxCount = IntArray(colCount)
            if (boxWeight.size < colWeightSize) boxWeight = DoubleArray(colWeightSize)
            if (boxRowWeight.size < rowWeightSize) boxRowWeight = DoubleArray(rowWeightSize)
        }
    }

    /** Image 的有效区域 */
    private class Region(val left: Int, val top: Int, val width: Int, val height: Int)

    private fun regionOf(image: Image): Region {
        val crop = image.cropRect
        if (crop != null && crop.width() > 0 && crop.height() > 0 &&
            crop.left >= 0 && crop.top >= 0 && crop.right <= image.width && crop.bottom <= image.height
        ) {
            return Region(crop.left, crop.top, crop.width(), crop.height())
        }
        return Region(0, 0, image.width, image.height)
    }

    /**
     * 色彩标准取值与 MediaFormat.KEY_COLOR_STANDARD 一致：
     * 1 = BT.709，4 = BT.601 NTSC，5 = BT.601 PAL，其余按高度猜（>= 720 用 709）。
     */
    fun matrixFor(height: Int, colorStandard: Int): Int = when (colorStandard) {
        1 -> MATRIX_BT709
        4, 5 -> MATRIX_BT601
        else -> if (height >= 720) MATRIX_BT709 else MATRIX_BT601
    }

    fun rotatedWidth(w: Int, h: Int, rotation: Int): Int =
        if (rotation == 90 || rotation == 270) h else w

    fun rotatedHeight(w: Int, h: Int, rotation: Int): Int =
        if (rotation == 90 || rotation == 270) w else h

    /** Image 的有效宽高，优先取 cropRect */
    fun imageSize(image: Image): Pair<Int, Int> {
        val region = regionOf(image)
        return region.width to region.height
    }

    /**
     * YUV420（Image 一定是 YUV_420_888，按各平面的 pixelStride 自动兼容 I420 与 NV12）转 RGB888，
     * 并在转换时按 rotation 把画面转正。outW/outH 必须是转正后的尺寸。
     */
    fun yuv420ToRgb(
        image: Image,
        dst: ByteBuffer,
        outW: Int,
        outH: Int,
        rotation: Int,
        matrix: Int,
        fullRange: Boolean = false,
        scratch: Scratch
    ) {
        if (image.format != FORMAT_YUV_420_888) {
            throw EnhanceException("不支持的解码输出格式：${image.format}")
        }
        val planes = image.planes
        if (planes.size < 3) throw EnhanceException("解码帧平面数量异常：${planes.size}")
        val region = regionOf(image)
        val srcW = region.width
        val srcH = region.height
        if (outW != rotatedWidth(srcW, srcH, rotation) || outH != rotatedHeight(srcW, srcH, rotation)) {
            throw EnhanceException(
                "帧尺寸与预期不符：预期 ${rotatedWidth(srcW, srcH, rotation)}x${rotatedHeight(srcW, srcH, rotation)}，实际 ${outW}x${outH}"
            )
        }
        val len = outW * outH * 3
        if (dst.capacity() < len) {
            throw EnhanceException("帧缓冲区容量不足：需要 $len 字节，实际 ${dst.capacity()} 字节")
        }
        val cw = (srcW + 1) / 2
        val ch = (srcH + 1) / 2
        scratch.ensurePlanes(srcW * srcH, cw * ch, maxOf(srcW, cw))
        readPlane(planes[0], region.left, region.top, srcW, srcH, scratch.y, scratch.row)
        readPlane(planes[1], region.left / 2, region.top / 2, cw, ch, scratch.u, scratch.row)
        readPlane(planes[2], region.left / 2, region.top / 2, cw, ch, scratch.v, scratch.row)

        scratch.ensureRgb(len)
        val out = scratch.rgb
        val yArr = scratch.y
        val uArr = scratch.u
        val vArr = scratch.v
        val rot = ((rotation % 360) + 360) % 360
        val px = IntArray(3)
        for (sy in 0 until srcH) {
            val yRow = sy * srcW
            val uvRow = (sy shr 1) * cw
            for (sx in 0 until srcW) {
                // 逐像素公式抽在 VideoColor.yuvToRgb 里，限幅分支与改动前逐位一致
                VideoColor.yuvToRgb(
                    yArr[yRow + sx].toInt() and 0xFF,
                    uArr[uvRow + (sx shr 1)].toInt() and 0xFF,
                    vArr[uvRow + (sx shr 1)].toInt() and 0xFF,
                    matrix,
                    fullRange,
                    px
                )
                val dx: Int
                val dy: Int
                when (rot) {
                    90 -> {
                        dx = srcH - 1 - sy
                        dy = sx
                    }
                    180 -> {
                        dx = srcW - 1 - sx
                        dy = srcH - 1 - sy
                    }
                    270 -> {
                        dx = sy
                        dy = srcW - 1 - sx
                    }
                    else -> {
                        dx = sx
                        dy = sy
                    }
                }
                val di = (dy * outW + dx) * 3
                out[di] = clampByte(px[0])
                out[di + 1] = clampByte(px[1])
                out[di + 2] = clampByte(px[2])
            }
        }
        dst.clear()
        dst.put(out, 0, len)
        dst.flip()
    }

    /**
     * RGB888 转 NV12（Y 平面在前，UV 交错在后），按 dstStride / dstSliceHeight 写入，
     * 兼容带行对齐的编码器输入缓冲。dstStride 必须不小于 w 且为偶数（色度按 2 字节一对写入，
     * 奇数 stride 会越界）；dst 容量必须不小于
     * dstStride*dstSliceHeight + dstStride*((h+1)/2)。
     */
    fun rgbToNv12(
        src: ByteBuffer,
        w: Int,
        h: Int,
        dst: ByteBuffer,
        dstStride: Int,
        dstSliceHeight: Int,
        matrix: Int,
        scratch: Scratch
    ) {
        val ySize = dstStride * dstSliceHeight
        if (dstStride < w || (dstStride and 1) != 0) {
            throw EnhanceException("编码输入行跨度无效：stride=$dstStride，宽度=$w（要求 stride 不小于宽度且为偶数）")
        }
        val need = ySize + dstStride * ((h + 1) / 2)
        if (dst.capacity() < need) {
            throw EnhanceException("编码输入缓冲区过小：需要 $need 字节，实际 ${dst.capacity()} 字节")
        }
        val rgb = readInto(src, w * h * 3, scratch)
        scratch.ensureRgb2(need)
        val out = scratch.rgb2
        val bt709 = matrix == MATRIX_BT709
        for (r in 0 until h) {
            val row = r * w * 3
            val yRow = r * dstStride
            for (c in 0 until w) {
                val i = row + c * 3
                val red = rgb[i].toInt() and 0xFF
                val green = rgb[i + 1].toInt() and 0xFF
                val blue = rgb[i + 2].toInt() and 0xFF
                val y = if (bt709) {
                    ((47 * red + 157 * green + 16 * blue + 128) shr 8) + 16
                } else {
                    ((66 * red + 129 * green + 25 * blue + 128) shr 8) + 16
                }
                out[yRow + c] = clampByte(y)
            }
        }
        // 色度取 2x2 平均，系数先累加再右移 10 位（等价于先平均再换算）
        for (cr in 0 until (h + 1) / 2) {
            val r0 = cr * 2
            val r1 = minOf(r0 + 1, h - 1)
            for (cc in 0 until (w + 1) / 2) {
                val c0 = cc * 2
                val c1 = minOf(c0 + 1, w - 1)
                val i00 = (r0 * w + c0) * 3
                val i01 = (r0 * w + c1) * 3
                val i10 = (r1 * w + c0) * 3
                val i11 = (r1 * w + c1) * 3
                var red = 0
                var green = 0
                var blue = 0
                for (i in intArrayOf(i00, i01, i10, i11)) {
                    red += rgb[i].toInt() and 0xFF
                    green += rgb[i + 1].toInt() and 0xFF
                    blue += rgb[i + 2].toInt() and 0xFF
                }
                val u: Int
                val v: Int
                if (bt709) {
                    u = ((-26 * red - 87 * green + 112 * blue + 512) shr 10) + 128
                    v = ((112 * red - 102 * green - 10 * blue + 512) shr 10) + 128
                } else {
                    u = ((-38 * red - 74 * green + 112 * blue + 512) shr 10) + 128
                    v = ((112 * red - 94 * green - 18 * blue + 512) shr 10) + 128
                }
                val idx = ySize + cr * dstStride + cc * 2
                out[idx] = clampByte(u)
                out[idx + 1] = clampByte(v)
            }
        }
        dst.clear()
        dst.put(out, 0, need)
        dst.flip()
    }

    /**
     * 缩放 RGB888，src 与 dst 尺寸不同时才需要。
     *
     * 缩小（dstW <= srcW 且 dstH <= srcH）走面积平均（box）：每个目标像素取它覆盖的所有源像素的
     * 精确加权平均，比例不是整数时（如 1.5x 的「4x 输出 → 1.5x」，比例 2.667）也不会漏采样，
     * 因此不会混叠；比例恰为 2 时逐像素等价于 2×2 均值。
     * 放大（任一轴变大）保持双线性，与改动前逐像素一致。
     */
    fun scaleRgb(
        src: ByteBuffer,
        srcW: Int,
        srcH: Int,
        dst: ByteBuffer,
        dstW: Int,
        dstH: Int,
        scratch: Scratch
    ) {
        if (srcW == dstW && srcH == dstH) {
            copyRgb(src, dst, srcW * srcH * 3)
            return
        }
        val dstLen = dstW * dstH * 3
        if (dst.capacity() < dstLen) {
            throw EnhanceException("帧缓冲区容量不足：需要 $dstLen 字节，实际 ${dst.capacity()} 字节")
        }
        val s = readInto(src, srcW * srcH * 3, scratch)
        scratch.ensureRgb2(dstLen)
        val out = scratch.rgb2
        if (dstW <= srcW && dstH <= srcH) {
            boxDownscale(s, srcW, srcH, out, dstW, dstH, scratch)
        } else {
            bilinearScale(s, srcW, srcH, out, dstW, dstH)
        }
        dst.clear()
        dst.put(out, 0, dstLen)
        dst.flip()
    }

    /** 放大用双线性，取样点 (x+0.5)*ratio-0.5，与改动前的实现逐像素一致 */
    private fun bilinearScale(
        s: ByteArray,
        srcW: Int,
        srcH: Int,
        out: ByteArray,
        dstW: Int,
        dstH: Int
    ) {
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
    }

    /**
     * 面积平均（box）下采样：目标像素 [x*srcW/dstW, (x+1)*srcW/dstW) 覆盖到的源像素按覆盖长度加权。
     * 比例恰为 2 时每个权重都是 1，结果是 2×2 均值的四舍五入（floor(sum/4+0.5)）。
     */
    private fun boxDownscale(
        s: ByteArray,
        srcW: Int,
        srcH: Int,
        out: ByteArray,
        dstW: Int,
        dstH: Int,
        scratch: Scratch
    ) {
        // 一根轴上单个目标像素最多覆盖 ceil(ratio)+1 个源像素，再留 1 个余量
        val tapX = (srcW + dstW - 1) / dstW + 2
        val tapY = (srcH + dstH - 1) / dstH + 2
        scratch.ensureBox(dstW, dstW * tapX, tapY)
        val colStart = scratch.boxStart
        val colCount = scratch.boxCount
        val colWeight = scratch.boxWeight
        val rowWeight = scratch.boxRowWeight

        // 横向覆盖范围与权重只算一次，所有行共用
        for (x in 0 until dstW) {
            val xs = x.toDouble() * srcW / dstW
            val xe = (x + 1).toDouble() * srcW / dstW
            var c0 = x * srcW / dstW
            var c1 = ((x + 1) * srcW + dstW - 1) / dstW
            if (c0 < 0) c0 = 0
            if (c1 > srcW) c1 = srcW
            if (c1 <= c0) c1 = minOf(c0 + 1, srcW)
            var n = 0
            var first = c0
            val base = x * tapX
            for (i in c0 until c1) {
                val w = minOf(xe, (i + 1).toDouble()) - maxOf(xs, i.toDouble())
                if (w > 0.0 && n < tapX) {
                    if (n == 0) first = i
                    colWeight[base + n] = w
                    n++
                }
            }
            colStart[x] = first
            colCount[x] = n
        }

        for (y in 0 until dstH) {
            val ys = y.toDouble() * srcH / dstH
            val ye = (y + 1).toDouble() * srcH / dstH
            var r0 = y * srcH / dstH
            var r1 = ((y + 1) * srcH + dstH - 1) / dstH
            if (r0 < 0) r0 = 0
            if (r1 > srcH) r1 = srcH
            if (r1 <= r0) r1 = minOf(r0 + 1, srcH)
            var rn = 0
            var rowFirst = r0
            for (i in r0 until r1) {
                val w = minOf(ye, (i + 1).toDouble()) - maxOf(ys, i.toDouble())
                if (w > 0.0 && rn < tapY) {
                    if (rn == 0) rowFirst = i
                    rowWeight[rn] = w
                    rn++
                }
            }
            for (x in 0 until dstW) {
                val c0 = colStart[x]
                val cn = colCount[x]
                val wBase = x * tapX
                var ar = 0.0
                var ag = 0.0
                var ab = 0.0
                var total = 0.0
                for (rr in 0 until rn) {
                    val wy = rowWeight[rr]
                    val rowBase = (rowFirst + rr) * srcW * 3
                    for (cc in 0 until cn) {
                        val si = rowBase + (c0 + cc) * 3
                        val w = wy * colWeight[wBase + cc]
                        ar += w * (s[si].toInt() and 0xFF)
                        ag += w * (s[si + 1].toInt() and 0xFF)
                        ab += w * (s[si + 2].toInt() and 0xFF)
                        total += w
                    }
                }
                val di = (y * dstW + x) * 3
                if (total > 0.0) {
                    out[di] = (ar / total + 0.5).toInt().toByte()
                    out[di + 1] = (ag / total + 0.5).toInt().toByte()
                    out[di + 2] = (ab / total + 0.5).toInt().toByte()
                } else {
                    // 权重全为 0 只可能出现在极端取整上，退回最近邻，避免 NaN
                    val si = (rowFirst * srcW + c0) * 3
                    out[di] = s[si]
                    out[di + 1] = s[si + 1]
                    out[di + 2] = s[si + 2]
                }
            }
        }
    }

    /** 时域融合：cur = cur*curWeight + prev*(1-curWeight)，结果写回 cur */
    fun blendRgb(cur: ByteBuffer, prev: ByteBuffer, w: Int, h: Int, curWeight: Float, scratch: Scratch) {
        if (cur === prev) return
        val len = w * h * 3
        val c = readInto(cur, len, scratch)
        // prev 原来没有容量校验：容量不够时 dup.get() 抛 BufferUnderflowException，看不出是缓冲区问题
        if (prev.capacity() < len) {
            throw EnhanceException("帧缓冲区容量不足：需要 $len 字节，实际 ${prev.capacity()} 字节")
        }
        scratch.ensureRgb2(len)
        val p = scratch.rgb2
        val dup = prev.duplicate()
        dup.clear()
        dup.get(p, 0, len)
        val cw = Math.round(curWeight * 256f).coerceIn(0, 256)
        val pw = 256 - cw
        for (i in 0 until len) {
            val a = c[i].toInt() and 0xFF
            val b = p[i].toInt() and 0xFF
            c[i] = ((a * cw + b * pw + 128) shr 8).toByte()
        }
        cur.clear()
        cur.put(c, 0, len)
        cur.flip()
    }

    /** 拷贝 RGB888，长度 length 字节 */
    fun copyRgb(src: ByteBuffer, dst: ByteBuffer, length: Int) {
        if (src === dst) return
        if (dst.capacity() < length) {
            throw EnhanceException("帧缓冲区容量不足：需要 $length 字节，实际 ${dst.capacity()} 字节")
        }
        val s = src.duplicate()
        s.clear()
        s.limit(length)
        dst.clear()
        dst.put(s)
        dst.flip()
    }

    /** 把 src 的前 len 字节读进 scratch.rgb，返回该数组 */
    private fun readInto(src: ByteBuffer, len: Int, scratch: Scratch): ByteArray {
        if (src.capacity() < len) {
            throw EnhanceException("帧缓冲区容量不足：需要 $len 字节，实际 ${src.capacity()} 字节")
        }
        scratch.ensureRgb(len)
        val dup = src.duplicate()
        dup.clear()
        dup.get(scratch.rgb, 0, len)
        return scratch.rgb
    }

    /** 按 rowStride / pixelStride 读一个平面到紧凑数组，兼容 I420（pixelStride=1）与 NV12（pixelStride=2） */
    private fun readPlane(
        plane: Image.Plane,
        left: Int,
        top: Int,
        w: Int,
        h: Int,
        out: ByteArray,
        rowTmp: ByteArray
    ) {
        if (w <= 0 || h <= 0) return
        val buf = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        // 越界原来会抛 BufferUnderflowException / IndexOutOfBoundsException（英文、看不出是解码器输出问题）
        val need = (top + h - 1).toLong() * rowStride + left.toLong() * pixelStride +
            (w - 1).toLong() * pixelStride + 1L
        if (need > buf.capacity().toLong()) {
            throw EnhanceException("解码平面容量不足：需要 " + need + " 字节，实际 " + buf.capacity() + " 字节")
        }
        var o = 0
        if (pixelStride == 1) {
            val dup = buf.duplicate()
            for (r in 0 until h) {
                val base = (top + r) * rowStride + left
                dup.position(base)
                dup.get(rowTmp, 0, w)
                System.arraycopy(rowTmp, 0, out, o, w)
                o += w
            }
        } else {
            for (r in 0 until h) {
                val rowBase = (top + r) * rowStride + left * pixelStride
                for (c in 0 until w) {
                    out[o++] = buf.get(rowBase + c * pixelStride)
                }
            }
        }
    }

    private fun clampByte(v: Int): Byte = when {
        v < 0 -> 0.toByte()
        v > 255 -> 255.toByte()
        else -> v.toByte()
    }
}

/**
 * 色彩元数据、量程与 HDR / 10-bit 判定。
 *
 * 全部是纯函数，只吃 Int / 可空 Int / 字符串，不碰 MediaFormat / MediaCodec，
 * 这样 JVM 单测能直接验证。MediaFormat 的取值在这里用字面量写死，
 * 避免单测编译依赖 android.media 的常量。
 */
object VideoColor {

    // 与 MediaFormat.KEY_COLOR_STANDARD 一致
    const val STANDARD_BT709 = 1
    const val STANDARD_BT601_NTSC = 4
    const val STANDARD_BT601_PAL = 5
    const val STANDARD_BT2020 = 6

    // 与 MediaFormat.KEY_COLOR_RANGE 一致
    const val RANGE_FULL = 1
    const val RANGE_LIMITED = 2

    // 与 MediaFormat.KEY_COLOR_TRANSFER 一致
    const val TRANSFER_SDR_VIDEO = 3
    const val TRANSFER_ST2084 = 6
    const val TRANSFER_HLG = 7

    /** 命中 HDR / 10-bit 时给用户看的提示原文 */
    const val REJECT_REASON = "检测到 HDR / 10-bit 视频，当前版本只支持 SDR 8-bit，请先转成 SDR"

    /** 写进编码器 MediaFormat 的色彩三元组 */
    data class Metadata(val standard: Int, val range: Int, val transfer: Int)

    /** 判定结果：rejected 为 true 时 reason 是给用户看的原文，detail 是命中的字段 */
    data class Verdict(val rejected: Boolean, val reason: String, val detail: String)

    /**
     * 编码器要写的色彩元数据。
     *
     * 编码输出的 YUV 由 PixelConvert.rgbToNv12 按限幅产生，矩阵就是解码时用的那个 matrix，
     * 所以这里必须与 matrixFor 的实际取值一致：BT.601 → COLOR_STANDARD_BT601_NTSC(4)，
     * BT.709 → COLOR_STANDARD_BT709(1)；量程恒为限幅，传递特性恒为 SDR。
     * （BT.601 NTSC 与 PAL 的差别只在副载波，矩阵系数相同，写 4 即可。）
     */
    fun metadataFor(matrix: Int): Metadata =
        if (matrix == PixelConvert.MATRIX_BT601) {
            Metadata(STANDARD_BT601_NTSC, RANGE_LIMITED, TRANSFER_SDR_VIDEO)
        } else {
            Metadata(STANDARD_BT709, RANGE_LIMITED, TRANSFER_SDR_VIDEO)
        }

    /** 只有显式声明全幅（COLOR_RANGE_FULL）才按全幅转换，缺键或未声明一律按限幅 */
    fun isFullRange(colorRange: Int?): Boolean = colorRange == RANGE_FULL

    /**
     * 10-bit profile 判定。profile 为 null（轨道没给）时放行。
     *
     * 依据 MediaCodecInfo.CodecProfileLevel 的常量值：
     * - HEVC：HEVCProfileMain10 = 2，HEVCProfileMain10HDR10 = 0x1000，
     *   HEVCProfileMain10HDR10Plus = 0x2000
     * - AVC：AVCProfileHigh10 = 0x10，AVCProfileHigh10Intra = 0x1000
     * - VP9：VP9Profile2 = 2（10-bit），VP9Profile3 = 3（12-bit）
     * - AV1：AV1ProfileMain10 = 2
     * - Dolby Vision 一律 10-bit，mime 命中就直接算 10-bit
     */
    fun isTenBitProfile(mime: String?, profile: Int?): Boolean {
        val m = mime?.lowercase() ?: return false
        if (m.startsWith("video/dolby-vision")) return true
        if (profile == null) return false
        return when {
            m.startsWith("video/hevc") || m.startsWith("video/hvc1") || m.startsWith("video/hev1") ->
                profile == 2 || profile == 4096 || profile == 8192
            m.startsWith("video/avc") -> profile == 16 || profile == 4096
            m.startsWith("video/x-vnd.android.vp9") || m.startsWith("video/vp9") ->
                profile == 2 || profile == 3
            m.startsWith("video/av01") -> profile == 2
            else -> false
        }
    }

    /**
     * HDR / 10-bit 判定：transfer 是 ST2084 / HLG、standard 是 BT.2020、
     * 或 profile 是 10-bit，任一命中就拒绝。字段缺失（null）一律放行，不做猜测。
     */
    fun inspect(
        mime: String?,
        colorStandard: Int?,
        colorTransfer: Int?,
        profile: Int?
    ): Verdict {
        val hits = ArrayList<String>()
        if (colorTransfer == TRANSFER_ST2084) hits.add("transfer=ST2084($colorTransfer)")
        if (colorTransfer == TRANSFER_HLG) hits.add("transfer=HLG($colorTransfer)")
        if (colorStandard == STANDARD_BT2020) hits.add("standard=BT.2020($colorStandard)")
        if (isTenBitProfile(mime, profile)) hits.add("profile=$profile(10-bit)")
        if (hits.isEmpty()) return Verdict(false, "", "")
        return Verdict(true, REJECT_REASON, hits.joinToString(", "))
    }

    /**
     * 单像素 YUV → RGB，结果夹到 0..255 写进 out[0..2]。
     *
     * 限幅分支与 PixelConvert 改动前的内联公式逐位一致（1192 = 1.164×1024）。
     * 全幅分支不做 16/235 收窄：Y 增益取 1.0（1024），色度系数按 BT.709 / BT.601 的
     * 全幅定义取 1.5748/0.1873/0.4681/1.8556 与 1.402/0.344/0.714（×1024 后取整）。
     */
    fun yuvToRgb(y: Int, u: Int, v: Int, matrix: Int, fullRange: Boolean, out: IntArray) {
        val uv = u - 128
        val vv = v - 128
        if (fullRange) {
            if (matrix == PixelConvert.MATRIX_BT709) {
                out[0] = clamp255((1024 * y + 1613 * vv + 512) shr 10)
                out[1] = clamp255((1024 * y - 192 * uv - 479 * vv + 512) shr 10)
                out[2] = clamp255((1024 * y + 1900 * uv + 512) shr 10)
            } else {
                out[0] = clamp255((1024 * y + 1436 * vv + 512) shr 10)
                out[1] = clamp255((1024 * y - 352 * uv - 731 * vv + 512) shr 10)
                out[2] = clamp255((1024 * y + 1815 * uv + 512) shr 10)
            }
        } else {
            val yv = y - 16
            if (matrix == PixelConvert.MATRIX_BT709) {
                out[0] = clamp255((1192 * yv + 1836 * vv + 512) shr 10)
                out[1] = clamp255((1192 * yv - 218 * uv - 546 * vv + 512) shr 10)
                out[2] = clamp255((1192 * yv + 2162 * uv + 512) shr 10)
            } else {
                out[0] = clamp255((1192 * yv + 1634 * vv + 512) shr 10)
                out[1] = clamp255((1192 * yv - 401 * uv - 833 * vv + 512) shr 10)
                out[2] = clamp255((1192 * yv + 2066 * uv + 512) shr 10)
            }
        }
    }

    private fun clamp255(v: Int): Int = if (v < 0) 0 else if (v > 255) 255 else v
}
