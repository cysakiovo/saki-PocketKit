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
 * - YUV 一律按限幅（16..235 / 16..240）处理，矩阵由调用方指定。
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
        for (sy in 0 until srcH) {
            val yRow = sy * srcW
            val uvRow = (sy shr 1) * cw
            for (sx in 0 until srcW) {
                val yv = (yArr[yRow + sx].toInt() and 0xFF) - 16
                val uv = (uArr[uvRow + (sx shr 1)].toInt() and 0xFF) - 128
                val vv = (vArr[uvRow + (sx shr 1)].toInt() and 0xFF) - 128
                val r: Int
                val g: Int
                val b: Int
                if (matrix == MATRIX_BT709) {
                    r = (1192 * yv + 1836 * vv + 512) shr 10
                    g = (1192 * yv - 218 * uv - 546 * vv + 512) shr 10
                    b = (1192 * yv + 2162 * uv + 512) shr 10
                } else {
                    r = (1192 * yv + 1634 * vv + 512) shr 10
                    g = (1192 * yv - 401 * uv - 833 * vv + 512) shr 10
                    b = (1192 * yv + 2066 * uv + 512) shr 10
                }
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
                out[di] = clampByte(r)
                out[di + 1] = clampByte(g)
                out[di + 2] = clampByte(b)
            }
        }
        dst.clear()
        dst.put(out, 0, len)
        dst.flip()
    }

    /**
     * RGB888 转 NV12（Y 平面在前，UV 交错在后），按 dstStride / dstSliceHeight 写入，
     * 兼容带行对齐的编码器输入缓冲。dst 容量必须不小于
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

    /** 双线性缩放 RGB888，src 与 dst 尺寸不同时才需要 */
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
        dst.clear()
        dst.put(out, 0, dstLen)
        dst.flip()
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
