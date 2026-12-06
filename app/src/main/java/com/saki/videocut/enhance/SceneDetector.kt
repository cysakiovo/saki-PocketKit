package com.saki.videocut.enhance

import java.nio.ByteBuffer

/**
 * 镜头切换检测：把相邻两帧各缩成 16x9 的亮度网格，再比较网格差异。
 * 硬切时大部分网格的亮度都会跳变；普通运动只有局部网格变化。
 *
 * 判定规则（保守，宁可多复制一帧也不出鬼影）：
 * - 平均绝对差 >= 0.30（满幅 1.0）直接判为切换；
 * - 或者平均绝对差 >= [madThreshold] 且差异超过 [cellThreshold] 的网格占比 >= [changedRatio]。
 */
class SceneDetector(
    private val madThreshold: Float = 0.16f,
    private val cellThreshold: Float = 0.10f,
    private val changedRatio: Float = 0.5f
) {

    companion object {
        private const val GRID_W = 16
        private const val GRID_H = 9
        private const val SAMPLES = 4
        private const val HARD_CUT = 0.30f
    }

    /** a、b 是相邻两帧（RGB888，尺寸相同），返回两帧之间是否存在镜头切换 */
    fun isCut(a: ByteBuffer, b: ByteBuffer, w: Int, h: Int): Boolean {
        if (w <= 0 || h <= 0) return false
        // fillGrid 用绝对索引 src.get(i) 读像素，容量不够原来会抛 IndexOutOfBoundsException（英文、看不出原因）
        val need = w.toLong() * h.toLong() * 3L
        if (a.capacity().toLong() < need || b.capacity().toLong() < need) {
            throw EnhanceException(
                "帧缓冲区容量不足：需要 " + need + " 字节，实际 " +
                    minOf(a.capacity(), b.capacity()) + " 字节"
            )
        }
        // 网格数组改成局部变量：原来放在实例字段里，两个协程（补帧 / 基准）共用一个实例会互相踩
        val gridA = FloatArray(GRID_W * GRID_H)
        val gridB = FloatArray(GRID_W * GRID_H)
        fillGrid(a, w, h, gridA)
        fillGrid(b, w, h, gridB)
        var sum = 0f
        var changed = 0
        for (i in gridA.indices) {
            val d = Math.abs(gridA[i] - gridB[i])
            sum += d
            if (d > cellThreshold) changed++
        }
        val mad = sum / gridA.size
        val ratio = changed.toFloat() / gridA.size
        return mad >= HARD_CUT || (mad >= madThreshold && ratio >= changedRatio)
    }

    /** 每个网格取 4x4 个采样点求平均亮度，归一化到 0..1 */
    private fun fillGrid(src: ByteBuffer, w: Int, h: Int, out: FloatArray) {
        for (gy in 0 until GRID_H) {
            val y0 = gy * h / GRID_H
            val y1 = maxOf(y0 + 1, (gy + 1) * h / GRID_H)
            for (gx in 0 until GRID_W) {
                val x0 = gx * w / GRID_W
                val x1 = maxOf(x0 + 1, (gx + 1) * w / GRID_W)
                var acc = 0f
                var n = 0
                for (sy in 0 until SAMPLES) {
                    val y = y0 + (y1 - y0 - 1) * sy / (SAMPLES - 1)
                    for (sx in 0 until SAMPLES) {
                        val x = x0 + (x1 - x0 - 1) * sx / (SAMPLES - 1)
                        val i = (y * w + x) * 3
                        val r = src.get(i).toInt() and 0xFF
                        val g = src.get(i + 1).toInt() and 0xFF
                        val b = src.get(i + 2).toInt() and 0xFF
                        acc += (0.299f * r + 0.587f * g + 0.114f * b) / 255f
                        n++
                    }
                }
                out[gy * GRID_W + gx] = if (n > 0) acc / n else 0f
            }
        }
    }
}
