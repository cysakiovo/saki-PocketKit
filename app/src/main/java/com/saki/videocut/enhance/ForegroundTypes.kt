package com.saki.videocut.enhance

/**
 * 前台服务类型的纯逻辑选择。
 *
 * 不 import 任何 Android 框架类，JVM 单测可以直接调用；EnhanceService 再把这里的结果
 * 映射成 ServiceInfo.FOREGROUND_SERVICE_TYPE_* 传给 startForeground。
 */
object ForegroundTypes {
    /** dataSync：API 29 起可用；数值与 ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC 一致 */
    const val DATA_SYNC = 1

    /** mediaProcessing：API 35 起可用；数值与 ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING 一致 */
    const val MEDIA_PROCESSING = 8192

    /** 清单里为 EnhanceService 声明的类型 */
    const val MANIFEST_TYPES = "dataSync|mediaProcessing"
}

/**
 * 按系统版本选前台服务类型：
 * - API >= 35：mediaProcessing（补帧 / 超分属于媒体处理）
 * - API 29..34：dataSync（带类型的 startForeground 重载从 API 29 才有）
 * - API < 29：null，调用方改用不带类型的 startForeground
 */
fun foregroundServiceTypeFor(sdkInt: Int): Int? = when {
    sdkInt >= 35 -> ForegroundTypes.MEDIA_PROCESSING
    sdkInt >= 29 -> ForegroundTypes.DATA_SYNC
    else -> null
}
