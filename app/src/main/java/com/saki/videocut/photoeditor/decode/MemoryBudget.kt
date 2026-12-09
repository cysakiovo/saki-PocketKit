// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 saki-LinkDeck contributors
package com.saki.videocut.photoeditor.decode

import android.app.ActivityManager
import android.content.Context

/**
 * 大图安全基建的内存预算常量与运行时预算计算。
 *
 * 硬上限（ADR-photo-toolbox §8 Q11）：预览 <= 2 MP，导出 <= 48 MP。
 * 运行时预算：导出时单张位图不超过可用堆的 25%，超出则继续降采样。
 */
object MemoryBudget {

    /** 预览位图像素上限：2 MP。 */
    const val PREVIEW_MAX_PIXELS: Long = 2L * 1024L * 1024L

    /** 导出位图像素上限：48 MP。 */
    const val EXPORT_MAX_PIXELS: Long = 48L * 1024L * 1024L

    /** ARGB_8888 每像素字节数。 */
    const val BYTES_PER_PIXEL: Long = 4L

    /** 导出单张位图最多占用堆的比例。 */
    private const val EXPORT_HEAP_FRACTION = 0.25

    /** 导出预算下限，避免小堆设备上过度降采样。 */
    private const val MIN_EXPORT_BUDGET_BYTES = 64L * 1024L * 1024L

    fun totalHeapBytes(): Long = Runtime.getRuntime().maxMemory()

    fun availableHeapBytes(): Long = Runtime.getRuntime().let {
        it.maxMemory() - (it.totalMemory() - it.freeMemory())
    }

    fun isLowRamDevice(context: Context): Boolean {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        return manager?.isLowRamDevice == true
    }

    /** 单张导出位图允许占用的字节数。 */
    fun exportBudgetBytes(): Long {
        val byHeap = (totalHeapBytes() * EXPORT_HEAP_FRACTION).toLong()
        return maxOf(MIN_EXPORT_BUDGET_BYTES, byHeap)
    }
}
