// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 saki-LinkDeck contributors
package com.saki.videocut.photoeditor.exif

import android.content.Context
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
// S6：方向换算走纯函数 ExifGeometry（可 JVM 单测），这里只负责把原始尺寸与方向拼起来
import com.saki.videocut.photo.core.ExifGeometry
import com.saki.videocut.photo.core.ImgSize
import com.saki.videocut.photoeditor.decode.ImageSizeProbe
import java.io.File

/** 一条可展示的 EXIF 记录。[editable] 为 false 的标签（位置）不在编辑器里开放改写。 */
data class ExifEntry(val tag: String, val label: String, val value: String, val editable: Boolean)

/** 导出时的 EXIF 策略。 */
enum class ExifPolicy(val label: String) {
    Keep("保留 EXIF"),
    StripGps("仅清除位置"),
    StripAll("一键清除全部 EXIF")
}

/**
 * EXIF 查看 / 编辑 / 清除。
 *
 * 依赖 androidx.exifinterface:exifinterface:1.4.2（Apache-2.0，Google Maven）。
 * 原计划的 JitPack exif 8.4.4 AAR 在 aar-metadata 里声明
 * coreLibraryDesugaringEnabled=true，必须改 app 模块 build.gradle.kts（禁区），
 * 故按任务书回退方案改用 androidx 版本。
 *
 * 「一键清除」= 导出时不复制任何标签（输出文件不含 EXIF 段）；
 * 「仅清位置」= 不复制 GPS 标签；
 * 「改标签」= setAttribute(tag, value) / setAttribute(tag, null) 删除。
 */
object ExifTools {

    /** 展示用标签（tag -> 中文名）。 */
    private val DISPLAY: List<Pair<String, String>> = listOf(
        ExifInterface.TAG_MAKE to "制造商",
        ExifInterface.TAG_MODEL to "型号",
        ExifInterface.TAG_DATETIME_ORIGINAL to "拍摄时间",
        ExifInterface.TAG_DATETIME to "修改时间",
        ExifInterface.TAG_F_NUMBER to "光圈",
        ExifInterface.TAG_EXPOSURE_TIME to "快门",
        ExifInterface.TAG_ISO_SPEED_RATINGS to "ISO",
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY to "感光度",
        ExifInterface.TAG_FOCAL_LENGTH to "焦距",
        ExifInterface.TAG_LENS_MAKE to "镜头制造商",
        ExifInterface.TAG_LENS_MODEL to "镜头型号",
        ExifInterface.TAG_WHITE_BALANCE to "白平衡",
        ExifInterface.TAG_FLASH to "闪光灯",
        ExifInterface.TAG_ORIENTATION to "方向",
        ExifInterface.TAG_ARTIST to "作者",
        ExifInterface.TAG_COPYRIGHT to "版权",
        ExifInterface.TAG_SOFTWARE to "软件",
        ExifInterface.TAG_IMAGE_DESCRIPTION to "描述",
        ExifInterface.TAG_USER_COMMENT to "备注",
        ExifInterface.TAG_GPS_LATITUDE to "纬度",
        ExifInterface.TAG_GPS_LONGITUDE to "经度",
        ExifInterface.TAG_GPS_ALTITUDE to "海拔",
        ExifInterface.TAG_GPS_DATESTAMP to "GPS 日期",
    )

    /** 位置相关标签：StripGps 时不复制。 */
    val GPS_TAGS: Set<String> = setOf(
        ExifInterface.TAG_GPS_VERSION_ID,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_TIMESTAMP,
        ExifInterface.TAG_GPS_SATELLITES,
        ExifInterface.TAG_GPS_STATUS,
        ExifInterface.TAG_GPS_MEASURE_MODE,
        ExifInterface.TAG_GPS_DOP,
        ExifInterface.TAG_GPS_SPEED_REF,
        ExifInterface.TAG_GPS_SPEED,
        ExifInterface.TAG_GPS_TRACK_REF,
        ExifInterface.TAG_GPS_TRACK,
        ExifInterface.TAG_GPS_IMG_DIRECTION_REF,
        ExifInterface.TAG_GPS_IMG_DIRECTION,
        ExifInterface.TAG_GPS_MAP_DATUM,
        ExifInterface.TAG_GPS_DEST_LATITUDE_REF,
        ExifInterface.TAG_GPS_DEST_LATITUDE,
        ExifInterface.TAG_GPS_DEST_LONGITUDE_REF,
        ExifInterface.TAG_GPS_DEST_LONGITUDE,
        ExifInterface.TAG_GPS_DEST_BEARING_REF,
        ExifInterface.TAG_GPS_DEST_BEARING,
        ExifInterface.TAG_GPS_DEST_DISTANCE_REF,
        ExifInterface.TAG_GPS_DEST_DISTANCE,
        ExifInterface.TAG_GPS_PROCESSING_METHOD,
        ExifInterface.TAG_GPS_AREA_INFORMATION,
        ExifInterface.TAG_GPS_DATESTAMP,
        ExifInterface.TAG_GPS_DIFFERENTIAL,
        ExifInterface.TAG_GPS_H_POSITIONING_ERROR,
    )

    /** 复制白名单：从上游 AAR 的 169 个 TAG_ 常量里剔除 IFD 指针 / 偏移 / 缩略图 / 尺寸 / 方向等危险项。 */
    private val COPY_TAGS: List<String> = listOf(
        ExifInterface.TAG_BITS_PER_SAMPLE,
        ExifInterface.TAG_COMPRESSION,
        ExifInterface.TAG_PHOTOMETRIC_INTERPRETATION,
        ExifInterface.TAG_SAMPLES_PER_PIXEL,
        ExifInterface.TAG_PLANAR_CONFIGURATION,
        ExifInterface.TAG_Y_CB_CR_SUB_SAMPLING,
        ExifInterface.TAG_Y_CB_CR_POSITIONING,
        ExifInterface.TAG_X_RESOLUTION,
        ExifInterface.TAG_Y_RESOLUTION,
        ExifInterface.TAG_RESOLUTION_UNIT,
        ExifInterface.TAG_TRANSFER_FUNCTION,
        ExifInterface.TAG_WHITE_POINT,
        ExifInterface.TAG_PRIMARY_CHROMATICITIES,
        ExifInterface.TAG_Y_CB_CR_COEFFICIENTS,
        ExifInterface.TAG_REFERENCE_BLACK_WHITE,
        ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_IMAGE_DESCRIPTION,
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_SOFTWARE,
        ExifInterface.TAG_ARTIST,
        ExifInterface.TAG_COPYRIGHT,
        ExifInterface.TAG_EXIF_VERSION,
        ExifInterface.TAG_FLASHPIX_VERSION,
        ExifInterface.TAG_COLOR_SPACE,
        ExifInterface.TAG_GAMMA,
        ExifInterface.TAG_COMPONENTS_CONFIGURATION,
        ExifInterface.TAG_COMPRESSED_BITS_PER_PIXEL,
        ExifInterface.TAG_MAKER_NOTE,
        ExifInterface.TAG_USER_COMMENT,
        ExifInterface.TAG_RELATED_SOUND_FILE,
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_SUBSEC_TIME,
        ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
        ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
        ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_EXPOSURE_PROGRAM,
        ExifInterface.TAG_SPECTRAL_SENSITIVITY,
        ExifInterface.TAG_ISO_SPEED_RATINGS,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        ExifInterface.TAG_OECF,
        ExifInterface.TAG_SENSITIVITY_TYPE,
        ExifInterface.TAG_STANDARD_OUTPUT_SENSITIVITY,
        ExifInterface.TAG_RECOMMENDED_EXPOSURE_INDEX,
        ExifInterface.TAG_ISO_SPEED,
        ExifInterface.TAG_ISO_SPEED_LATITUDE_YYY,
        ExifInterface.TAG_ISO_SPEED_LATITUDE_ZZZ,
        ExifInterface.TAG_SHUTTER_SPEED_VALUE,
        ExifInterface.TAG_APERTURE_VALUE,
        ExifInterface.TAG_BRIGHTNESS_VALUE,
        ExifInterface.TAG_EXPOSURE_BIAS_VALUE,
        ExifInterface.TAG_MAX_APERTURE_VALUE,
        ExifInterface.TAG_SUBJECT_DISTANCE,
        ExifInterface.TAG_METERING_MODE,
        ExifInterface.TAG_LIGHT_SOURCE,
        ExifInterface.TAG_FLASH,
        ExifInterface.TAG_SUBJECT_AREA,
        ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FLASH_ENERGY,
        ExifInterface.TAG_SPATIAL_FREQUENCY_RESPONSE,
        ExifInterface.TAG_FOCAL_PLANE_X_RESOLUTION,
        ExifInterface.TAG_FOCAL_PLANE_Y_RESOLUTION,
        ExifInterface.TAG_FOCAL_PLANE_RESOLUTION_UNIT,
        ExifInterface.TAG_SUBJECT_LOCATION,
        ExifInterface.TAG_EXPOSURE_INDEX,
        ExifInterface.TAG_SENSING_METHOD,
        ExifInterface.TAG_FILE_SOURCE,
        ExifInterface.TAG_SCENE_TYPE,
        ExifInterface.TAG_CFA_PATTERN,
        ExifInterface.TAG_CUSTOM_RENDERED,
        ExifInterface.TAG_EXPOSURE_MODE,
        ExifInterface.TAG_WHITE_BALANCE,
        ExifInterface.TAG_DIGITAL_ZOOM_RATIO,
        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_SCENE_CAPTURE_TYPE,
        ExifInterface.TAG_GAIN_CONTROL,
        ExifInterface.TAG_CONTRAST,
        ExifInterface.TAG_SATURATION,
        ExifInterface.TAG_SHARPNESS,
        ExifInterface.TAG_DEVICE_SETTING_DESCRIPTION,
        ExifInterface.TAG_SUBJECT_DISTANCE_RANGE,
        ExifInterface.TAG_IMAGE_UNIQUE_ID,
        ExifInterface.TAG_CAMARA_OWNER_NAME,
        ExifInterface.TAG_CAMERA_OWNER_NAME,
        ExifInterface.TAG_BODY_SERIAL_NUMBER,
        ExifInterface.TAG_LENS_SPECIFICATION,
        ExifInterface.TAG_LENS_MAKE,
        ExifInterface.TAG_LENS_MODEL,
        ExifInterface.TAG_LENS_SERIAL_NUMBER,
        ExifInterface.TAG_GPS_VERSION_ID,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_TIMESTAMP,
        ExifInterface.TAG_GPS_SATELLITES,
        ExifInterface.TAG_GPS_STATUS,
        ExifInterface.TAG_GPS_MEASURE_MODE,
        ExifInterface.TAG_GPS_DOP,
        ExifInterface.TAG_GPS_SPEED_REF,
        ExifInterface.TAG_GPS_SPEED,
        ExifInterface.TAG_GPS_TRACK_REF,
        ExifInterface.TAG_GPS_TRACK,
        ExifInterface.TAG_GPS_IMG_DIRECTION_REF,
        ExifInterface.TAG_GPS_IMG_DIRECTION,
        ExifInterface.TAG_GPS_MAP_DATUM,
        ExifInterface.TAG_GPS_DEST_LATITUDE_REF,
        ExifInterface.TAG_GPS_DEST_LATITUDE,
        ExifInterface.TAG_GPS_DEST_LONGITUDE_REF,
        ExifInterface.TAG_GPS_DEST_LONGITUDE,
        ExifInterface.TAG_GPS_DEST_BEARING_REF,
        ExifInterface.TAG_GPS_DEST_BEARING,
        ExifInterface.TAG_GPS_DEST_DISTANCE_REF,
        ExifInterface.TAG_GPS_DEST_DISTANCE,
        ExifInterface.TAG_GPS_PROCESSING_METHOD,
        ExifInterface.TAG_GPS_AREA_INFORMATION,
        ExifInterface.TAG_GPS_DATESTAMP,
        ExifInterface.TAG_GPS_DIFFERENTIAL,
        ExifInterface.TAG_GPS_H_POSITIONING_ERROR,
        ExifInterface.TAG_INTEROPERABILITY_INDEX,
        ExifInterface.TAG_DNG_VERSION,
        ExifInterface.TAG_DEFAULT_CROP_SIZE,
        ExifInterface.TAG_ORF_PREVIEW_IMAGE_START,
        ExifInterface.TAG_ORF_ASPECT_FRAME,
        ExifInterface.TAG_RW2_SENSOR_BOTTOM_BORDER,
        ExifInterface.TAG_RW2_SENSOR_LEFT_BORDER,
        ExifInterface.TAG_RW2_SENSOR_RIGHT_BORDER,
        ExifInterface.TAG_RW2_SENSOR_TOP_BORDER,
        ExifInterface.TAG_RW2_ISO,
        ExifInterface.TAG_RW2_JPG_FROM_RAW,
        ExifInterface.TAG_XMP,
        ExifInterface.TAG_NEW_SUBFILE_TYPE,
        ExifInterface.TAG_SUBFILE_TYPE,
    )

    /** 永不复制：方向与尺寸由本项目管线自己决定。 */
    private val NEVER_COPY: Set<String> = setOf(
        ExifInterface.TAG_ORIENTATION,
        ExifInterface.TAG_IMAGE_WIDTH,
        ExifInterface.TAG_IMAGE_LENGTH
    )

    fun read(context: Context, uri: Uri): List<ExifEntry> {
        val entries = withExif(context, uri) { exif ->
            DISPLAY.mapNotNull { (tag, label) ->
                val value = runCatching { exif.getAttribute(tag) }.getOrNull() ?: return@mapNotNull null
                if (value.isBlank()) return@mapNotNull null
                ExifEntry(tag, label, value, editable = tag !in GPS_TAGS)
            }
        }
        return entries ?: emptyList()
    }

    fun hasGps(context: Context, uri: Uri): Boolean =
        withExif(context, uri) { exif ->
            runCatching { exif.getLatLong() != null }.getOrDefault(false)
        } ?: false

    fun orientation(context: Context, uri: Uri): Int =
        withExif(context, uri) { exif ->
            runCatching {
                exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
            }.getOrDefault(ExifInterface.ORIENTATION_UNDEFINED)
        } ?: ExifInterface.ORIENTATION_UNDEFINED

    /**
     * 按策略把源 EXIF 写到 [target]（必须是本地文件，saveAttributes 不支持流）。
     *
     * @param overrides tag -> 新值；值为 null 表示删除该标签。
     * @return 成功复制的标签数；失败（含目标格式不支持写入 EXIF）返回 Result.failure。
     */
    fun applyToFile(
        context: Context,
        sourceUri: Uri,
        target: File,
        policy: ExifPolicy,
        overrides: Map<String, String?>
    ): Result<Int> = runCatching {
        val values = LinkedHashMap<String, String>()
        if (policy != ExifPolicy.StripAll) {
            withExif(context, sourceUri) { exif ->
                COPY_TAGS.forEach { tag ->
                    if (tag in NEVER_COPY) return@forEach
                    if (policy == ExifPolicy.StripGps && tag in GPS_TAGS) return@forEach
                    val value = runCatching { exif.getAttribute(tag) }.getOrNull() ?: return@forEach
                    values[tag] = value
                }
            }
        }
        if (values.isEmpty() && overrides.isEmpty()) return@runCatching 0
        val destination = ExifInterface(target)
        var copied = 0
        values.forEach { (tag, value) ->
            runCatching { destination.setAttribute(tag, value) }.onSuccess { copied++ }
        }
        overrides.forEach { (tag, value) ->
            runCatching { destination.setAttribute(tag, value) }
        }
        destination.saveAttributes()
        copied
    }

    /**
     * 按 EXIF 方向换算后的"显示尺寸"（转正后宽高）。
     *
     * 相册缩略图、比对画布都需要它：解码器给的 outWidth/outHeight 是存储尺寸，
     * 竖拍照片（Orientation 6/8）不换算就会画成躺倒的。
     * 尺寸与方向的组合逻辑在 [ExifGeometry.effectiveSize]，可纯 JVM 单测。
     *
     * @return 转正后尺寸；读不到尺寸（流打不开 / 解码失败）时返回 null
     */
    fun effectiveSize(context: Context, uri: Uri): ImgSize? {
        val raw = ImageSizeProbe.probe(context, uri) ?: return null
        val orientation = orientation(context, uri)
        return ExifGeometry.effectiveSize(raw.width, raw.height, orientation)
    }

    private fun <T> withExif(context: Context, uri: Uri, block: (ExifInterface) -> T): T? {
        val stream = ImageSizeProbe.openStream(context, uri) ?: return null
        return runCatching { stream.use { block(ExifInterface(it)) } }.getOrNull()
    }
}
