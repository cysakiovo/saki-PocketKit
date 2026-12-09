// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 cysakiovo
// H3
package com.saki.videocut.photo.batch

import androidx.annotation.StringRes
import com.saki.videocut.R
import com.saki.videocut.photo.core.OverlayMath
import com.saki.videocut.photoeditor.ops.OutputFormat

/**
 * H3 批量处理的七项操作。
 *
 * 每一项都对应一次「读源图 -> 变换 -> 另存新文件」，源文件永不被覆盖。
 */
enum class BatchOpKind(@StringRes val labelRes: Int) {
    Compress(R.string.batch_op_compress),
    Convert(R.string.batch_op_convert),
    Resize(R.string.batch_op_resize),
    Watermark(R.string.batch_op_watermark),
    Sticker(R.string.batch_op_sticker),
    Rename(R.string.batch_op_rename),
    StripExif(R.string.batch_op_strip_exif);

    /** 是否需要在像素上叠加图层（水印 / 贴纸）。 */
    val isOverlay: Boolean
        get() = this == Watermark || this == Sticker

    /** 是否需要重新编码像素；重命名只复制字节，不动像素。 */
    val reencodes: Boolean
        get() = this != Rename

    companion object {
        /** 从 rememberSaveable 存的字符串还原；未知值退回压缩，保证旋转/恢复后界面可用。 */
        fun fromName(raw: String?): BatchOpKind =
            BatchOpKind.entries.firstOrNull { it.name == raw } ?: Compress
    }
}

/**
 * 批量参数集合。
 *
 * 只放原始类型 + 枚举，UI 层按字段拆进 rememberSaveable，恢复时重新组装。
 */
data class BatchParams(
    val op: BatchOpKind = BatchOpKind.Compress,
    val quality: Int = 80,
    val format: OutputFormat = OutputFormat.JPEG,
    val resizeLongEdge: Int = 0,
    val watermarkText: String = "",
    val anchor: String = OverlayMath.ANCHOR_BOTTOM_RIGHT,
    val overlayWidthRatio: Float = 0.25f,
    val overlayOpacity: Float = 1f,
    val stickerUri: String = "",
    val renamePattern: String = "{name}_{n}",
) {
    /** 编码画质，夹在 1..100。 */
    val qualitySafe: Int
        get() = quality.coerceIn(1, 100)

    /** 图层宽度占比，夹在 0.05..1。 */
    val widthRatioSafe: Float
        get() = overlayWidthRatio.coerceIn(0.05f, 1f)

    /** 图层不透明度，夹在 0..1。 */
    val opacitySafe: Float
        get() = overlayOpacity.coerceIn(0f, 1f)
}
