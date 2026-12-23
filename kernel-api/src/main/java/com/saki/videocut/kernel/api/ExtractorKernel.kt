package com.saki.videocut.kernel.api

import com.saki.videocut.extract.Extractor
import com.saki.videocut.live.LivePlatform

/**
 * 下载解析内核的入口契约。
 *
 * 内置实现随 App 打包；更新版由 App 从 GitHub Release 下载、校验并动态加载。
 * 所有解析器实现都通过 [Extractor] / [LivePlatform] 共享内核 API，返回的模型对象与 App 使用同一份父 classloader 类型。
 */
interface ExtractorKernel {
    val versionName: String
    val versionCode: Int

    /** 与旧 Registry.SPECIFIC 同序的专用解析器。 */
    val specific: List<Extractor>

    /** 与旧 Registry.GENERIC 同序的通用 / WebView / 未支持兜底。 */
    val generic: List<Extractor>

    /** 直播平台实现；按注册顺序尝试，平台实现必须在通用直链之前。 */
    val livePlatforms: List<LivePlatform>
}
