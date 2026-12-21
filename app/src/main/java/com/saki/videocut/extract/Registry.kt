package com.saki.videocut.extract

import com.saki.videocut.kernelhost.ExtractorKernelHost

/**
 * 解析器注册表：全部解析器由下载解析内核提供。
 * SPECIFIC：平台专用解析器，按顺序匹配，越具体的越靠前。
 * GENERIC：通用网页嗅探 + WebView 兜底，永远放最后。
 *
 * 每次读取都取当前生效内核（更新版成功加载后切换，否则为内置版）。
 */
internal object Registry {
    val SPECIFIC: List<Extractor> get() = ExtractorKernelHost.currentKernel().specific
    val GENERIC: List<Extractor> get() = ExtractorKernelHost.currentKernel().generic
}
