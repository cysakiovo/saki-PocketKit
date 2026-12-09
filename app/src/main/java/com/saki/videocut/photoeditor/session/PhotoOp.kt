// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 saki-LinkDeck contributors
package com.saki.videocut.photoeditor.session

/**
 * 编辑操作日志里的一环。
 *
 * 撤销/重做 = 重放日志，**不做全量位图快照**；
 * 每个 op 都只记参数，导出与预览都从「源位图 + ops」重放得到。
 */
sealed interface PhotoOp {

    /** 裁剪：归一化矩形，相对「应用到这里为止」的位图坐标系。 */
    data class Crop(val rect: NormalizedRect) : PhotoOp

    /** 旋转：90 / 180 / 270。 */
    data class Rotate(val degrees: Int) : PhotoOp

    /** 翻转：水平 / 垂直。 */
    data class Flip(val horizontal: Boolean, val vertical: Boolean) : PhotoOp

    /** 调整尺寸：目标像素宽高。 */
    data class Resize(val width: Int, val height: Int) : PhotoOp
}

fun PhotoOp.summary(): String = when (this) {
    is PhotoOp.Crop -> "裁剪"
    is PhotoOp.Rotate -> "旋转 " + degrees + " 度"
    is PhotoOp.Flip -> when {
        horizontal && vertical -> "水平+垂直翻转"
        horizontal -> "水平翻转"
        else -> "垂直翻转"
    }
    is PhotoOp.Resize -> "尺寸 " + width + "x" + height
}
