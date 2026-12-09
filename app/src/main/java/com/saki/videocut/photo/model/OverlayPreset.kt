// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 cysakiovo
package com.saki.videocut.photo.model

/**
 * S0 契约（R2）：修图与批量共用的叠加层预设。
 *
 * 所有位置与尺寸都是相对图片宽高的比例，与分辨率无关，因此同一份预设可以套到
 * 任意尺寸的图片上。序列化统一走 Gson（仓库已有依赖），不要引入 kotlinx-serialization。
 */
data class OverlayPreset(
    val version: Int = 1,
    val name: String = "",
    val layers: List<PresetLayer> = emptyList(),
)

/**
 * 单个叠加层。
 *
 * @param type "text" 或 "sticker"
 * @param anchor null 表示自由位置（用 [cx]/[cy]）；否则为 TOP_LEFT / TOP_CENTER / ... / CENTER
 * @param cx 中心点横坐标，占图片宽度比例（自由位置时使用）
 * @param cy 中心点纵坐标，占图片高度比例（自由位置时使用）
 * @param widthRatio 宽度 / 图片宽度
 * @param marginRatio 锚点模式下离边缘的距离 / 图片宽度
 * @param fontSizeRatio 字号 / 图片高度，批量缩放到不同分辨率时按比例换算
 * @param stickerAspect 贴纸自身宽高比；只给 [widthRatio] 时用它推导高度
 */
data class PresetLayer(
    val type: String,
    val anchor: String? = null,
    val cx: Float = 0.5f,
    val cy: Float = 0.5f,
    val widthRatio: Float = 0.2f,
    val marginRatio: Float = 0.03f,
    val rotationDeg: Float = 0f,
    val opacity: Float = 1f,
    val tiled: Boolean = false,

    // ---- 文字专用 ----
    val text: String? = null,
    val textColorArgb: Long? = null,
    val fontSizeRatio: Float = 0.06f,
    val fontWeight: Int = 700,
    val letterSpacingRatio: Float = 0f,
    val align: String = "CENTER",

    // ---- 贴纸专用 ----
    val stickerFile: String? = null,
    val stickerAspect: Float? = null,
)

/**
 * 工程文件：图库 → 修图 的续编入口。JSON 存 prefs 或 files，素材另存目录。
 *
 * @param opsJson 直接序列化 photoeditor/session 里现成的 OpLog 条目，不要另造结构
 */
data class PhotoProject(
    val version: Int = 1,
    val id: String = "",
    val sourceUri: String = "",
    val sourceWidth: Int = 0,
    val sourceHeight: Int = 0,
    val opsJson: String = "",
    val updatedAt: Long = 0L,
)
