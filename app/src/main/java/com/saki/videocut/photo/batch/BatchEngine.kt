// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 cysakiovo
// H3
package com.saki.videocut.photo.batch

import com.saki.videocut.photo.core.BatchRename
import com.saki.videocut.photo.core.ExifGeometry
import com.saki.videocut.photo.core.ImgSize
import com.saki.videocut.photo.core.OverlayMath
import com.saki.videocut.photoeditor.ops.OutputFormat

/** 参数校验结果；文案映射在 UI 层完成，纯逻辑层不放任何中文。 */
enum class BatchIssue { NoSelection, MissingWatermarkText, MissingSticker, EmptyPattern }

/** 单张失败记录。 */
data class BatchFailure(val index: Int, val name: String, val reason: String)

/**
 * 宽高比分组结果。
 *
 * [similarIndices] / [outlierIndices] / [baseIndex] 都是「所选图片列表」里的原始下标，
 * 只统计尺寸可用的项（[ImgSize.isValid] 为 false 的不参与分组，避免 aspect 除零）。
 */
data class BatchAspectPlan(
    val mixed: Boolean,
    val similarIndices: List<Int>,
    val outlierIndices: List<Int>,
    val baseIndex: Int,
)

/**
 * 批量处理的纯逻辑层：文件名生成、参数校验、宽高比分组、失败清单格式化。
 *
 * 这里不碰 android.* 与文件系统，全部可在 JVM 上直接单测。
 */
object BatchEngine {

    /** 宽高比容差，与 S5 OverlayMath 保持同一口径。 */
    const val ASPECT_TOLERANCE: Float = 0.02f

    /** 一次最多处理多少张（与 Photo Picker 的 maxItems 一致）。 */
    const val MAX_ITEMS: Int = 100

    /** 输出文件名长度上限，与 BatchRename.DEFAULT_MAX_LENGTH 一致。 */
    const val MAX_NAME_LENGTH: Int = 120

    /** 默认另存后缀：原名_batch.ext。 */
    const val NAME_SUFFIX: String = "_batch"

    /** 重命名序号起点（{n} 从 1 开始）。 */
    const val RENAME_START_AT: Int = 1

    /** 重名后缀最多尝试到 _999，防止异常输入把循环拖死。 */
    private const val MAX_DEDUPE_ATTEMPTS: Int = 999

    /** 扩展名缺失时的兜底名字（不含扩展名）。 */
    private const val FALLBACK_STEM: String = "image"

    /** 扩展名缺失时的兜底扩展名。 */
    private const val FALLBACK_EXTENSION: String = "jpg"

    /**
     * 参数校验。
     *
     * @return null 表示可以开始执行；否则返回具体缺失项，由 UI 翻译成提示文案
     */
    fun validate(params: BatchParams, selectionSize: Int): BatchIssue? = when {
        selectionSize <= 0 -> BatchIssue.NoSelection
        params.op == BatchOpKind.Watermark && params.watermarkText.isBlank() -> BatchIssue.MissingWatermarkText
        params.op == BatchOpKind.Sticker && params.stickerUri.isBlank() -> BatchIssue.MissingSticker
        params.op == BatchOpKind.Rename && params.renamePattern.isBlank() -> BatchIssue.EmptyPattern
        else -> null
    }

    /** 去掉最后一个扩展名；无扩展名或点开头时原样返回。 */
    fun stripExtension(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(0, dot) else name
    }

    /** 取扩展名（小写、不含点）；无扩展名返回空串。 */
    fun extensionOf(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0 && dot < name.length - 1) name.substring(dot + 1).lowercase() else ""
    }

    /**
     * 默认另存名：原名_batch.ext。
     *
     * 结果先过 [BatchRename.sanitize]（它会在截断时保住扩展名），再拼新扩展名；
     * 长度预算按扩展名扣减，保证最终名字不超过 [MAX_NAME_LENGTH]。
     */
    fun outputName(originalName: String, newExtension: String): String {
        val rawStem = stripExtension(originalName)
        val stem = if (rawStem.isBlank()) FALLBACK_STEM else rawStem
        val ext = newExtension.lowercase().trimStart('.')
        val room = if (ext.isEmpty()) MAX_NAME_LENGTH else (MAX_NAME_LENGTH - ext.length - 1).coerceAtLeast(16)
        val safeStem = BatchRename.sanitize(stem + NAME_SUFFIX, room)
        return if (ext.isEmpty()) safeStem else safeStem + "." + ext
    }

    /**
     * 整批去重：把 [taken]（磁盘/相册里已存在的名字）并进已占用集合，
     * 冲突时依次尝试 _1、_2……（比较忽略大小写，输出保留原大小写）。
     *
     * 注：photo/core/BatchRename.dedupe 用的是 -1/-2 后缀且不查磁盘，
     * 这里按 H3 规格用 _N 后缀并自己维护已占用集合。
     */
    fun reserve(requested: List<String>, taken: Collection<String>): List<String> {
        val used = LinkedHashSet<String>()
        taken.forEach { used.add(it.lowercase()) }
        val out = ArrayList<String>(requested.size)
        requested.forEach { raw ->
            val name = BatchRename.sanitize(raw, MAX_NAME_LENGTH)
            out.add(if (used.add(name.lowercase())) name else uniqueVariant(name, used))
        }
        return out
    }

    /** 为冲突名字找下一个可用变体。 */
    private fun uniqueVariant(name: String, used: MutableSet<String>): String {
        // 保留原扩展名大小写：Photo.JPG 冲突时得到 Photo_1.JPG，而不是 Photo_1.jpg
        val dot = name.lastIndexOf('.')
        val hasExt = dot > 0 && dot < name.length - 1
        val stem = if (hasExt) name.substring(0, dot) else name
        val ext = if (hasExt) name.substring(dot + 1) else ""
        var candidate = name
        var attempt = 1
        while (attempt <= MAX_DEDUPE_ATTEMPTS) {
            val suffix = "_" + attempt
            val extBudget = if (ext.isEmpty()) 0 else ext.length + 1
            val room = (MAX_NAME_LENGTH - suffix.length - extBudget).coerceAtLeast(1)
            val trimmed = if (stem.length > room) stem.substring(0, room) else stem
            candidate = if (ext.isEmpty()) trimmed + suffix else trimmed + suffix + "." + ext
            if (used.add(candidate.lowercase())) return candidate
            attempt++
        }
        return candidate
    }

    /**
     * 按宽高比对所选图片分组（容差默认 0.02）。
     *
     * [BatchAspectPlan.mixed] 为 true 表示存在与第一张比例不同的图片，
     * UI 只有在 mixed 时才弹三选警告。
     */
    fun aspectPlan(sizes: List<ImgSize>, tolerance: Float = ASPECT_TOLERANCE): BatchAspectPlan {
        if (sizes.isEmpty()) return BatchAspectPlan(false, emptyList(), emptyList(), -1)
        val validIndices = sizes.indices.filter { sizes[it].isValid }
        if (validIndices.isEmpty()) {
            return BatchAspectPlan(false, sizes.indices.toList(), emptyList(), 0)
        }
        val subset = validIndices.map { sizes[it] }
        val groups = OverlayMath.groupByAspect(subset, tolerance)
        val similar = groups.similar.map { validIndices[it] }
        val outliers = groups.outliers.map { validIndices[it] }
        val base = if (groups.baseIndex in validIndices.indices) validIndices[groups.baseIndex] else validIndices.first()
        return BatchAspectPlan(outliers.isNotEmpty(), similar, outliers, base)
    }

    /** EXIF 方向 -> 需要顺时针旋转的角度（0/90/180/270）。 */
    fun rotationDegrees(orientation: Int): Int = when (ExifGeometry.normalizeOrientation(orientation)) {
        ExifGeometry.ORIENTATION_ROTATE_90 -> 90
        ExifGeometry.ORIENTATION_ROTATE_180 -> 180
        ExifGeometry.ORIENTATION_ROTATE_270 -> 270
        else -> 0
    }

    /**
     * 按「长边不超过 [longEdge]」等比换算目标尺寸。
     *
     * [longEdge] <= 0 或原图本身就小于目标时原样返回。
     */
    fun targetSize(size: ImgSize, longEdge: Int): ImgSize {
        if (!size.isValid || longEdge <= 0) return size
        val longest = maxOf(size.width, size.height)
        if (longest <= longEdge) return size
        val scale = longEdge.toFloat() / longest.toFloat()
        return ImgSize(
            (size.width * scale).toInt().coerceAtLeast(1),
            (size.height * scale).toInt().coerceAtLeast(1),
        )
    }

    /** 每张图最终用哪种编码格式：转换按用户选的，其余沿用源扩展名。 */
    fun formatFor(op: BatchOpKind, params: BatchParams, originalName: String): OutputFormat =
        if (op == BatchOpKind.Convert) params.format else compressFormat(extensionOf(originalName))

    /** 源扩展名 -> 输出格式；认不出来的按 JPEG 处理。 */
    fun compressFormat(extension: String): OutputFormat = when (extension.lowercase()) {
        "png" -> OutputFormat.PNG
        "webp" -> OutputFormat.WEBP
        else -> OutputFormat.JPEG
    }

    /**
     * 按模板生成重命名后的输出名。
     *
     * 模板为空、或生成结果与原文件名相同（会覆盖原图）时，退回默认的 原名_batch.ext。
     */
    fun renamedName(originalName: String, index: Int, startAt: Int, pattern: String, dateYmd: String): String {
        val sourceExt = extensionOf(originalName).ifEmpty { FALLBACK_EXTENSION }
        if (pattern.isBlank()) return outputName(originalName, sourceExt)
        val generated = BatchRename.apply(pattern, index, startAt, originalName, dateYmd)
        val name = BatchRename.sanitize(generated, MAX_NAME_LENGTH)
        if (name.equals(originalName, ignoreCase = true)) {
            return outputName(originalName, sourceExt)
        }
        return name
    }

    /** 失败清单纯文本：序号+制表符+原名+制表符+原因，一行一条。 */
    fun failureReport(failures: List<BatchFailure>): String {
        val builder = StringBuilder()
        failures.forEach { failure ->
            val reason = failure.reason
                .replace('\n', ' ')
                .replace('\r', ' ')
                .replace('\t', ' ')
            builder.append(failure.index + 1).append('\t')
                .append(failure.name).append('\t')
                .append(reason).append('\n')
        }
        return builder.toString()
    }

    /** 进度比例，夹在 0..1。 */
    fun progress(done: Int, total: Int): Float =
        if (total <= 0) 0f else (done.toFloat() / total.toFloat()).coerceIn(0f, 1f)
}
