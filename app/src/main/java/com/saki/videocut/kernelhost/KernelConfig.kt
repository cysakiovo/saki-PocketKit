package com.saki.videocut.kernelhost

import com.saki.videocut.update.UpdateConfig
import com.saki.videocut.update.UpdateSource

enum class KernelChannel(val id: String, val tag: String) {
    STABLE("stable", "download-kernel-stable"),
    PREVIEW("preview", "download-kernel-preview");

    companion object {
        fun fromId(id: String?): KernelChannel = entries.firstOrNull { it.id == id } ?: STABLE
    }
}

object KernelConfig {
    const val PREF_FILE = "saki_kernel"
    const val IMPL_PREFIX = "com.saki.videocut.kernel.impl."
    const val IMPL_CLASS = "com.saki.videocut.kernel.impl.DownloadKernelImpl"
    const val MANIFEST_NAME = "kernel.json"

    /**
     * 内核 APK 签名证书 SHA-256（大写、无冒号）。
     * 与 /root/work/_apps/_keystore/pocketkit-kernel.jks 对应；换密钥必须同时发新版 App。
     */
    const val CERT_SHA256 = "1C31DEFFF01BF09BEDDE62F61594F626717D09782B5823664BA8AF4E3154F72C"

    const val KEY_AUTO_CHECK = "auto_check"
    const val KEY_CHANNEL = "channel"
    const val KEY_LAST_CHECK_AT = "last_check_at"
    const val KEY_ACTIVE_CODE = "active_code"
    const val KEY_PENDING_CODE = "pending_code"
    const val KEY_BAD_CODE = "bad_code"

    fun manifestBase(channel: KernelChannel, source: UpdateSource): String {
        val release = "https://github.com/${UpdateConfig.GITHUB_OWNER}/${UpdateConfig.GITHUB_REPO}/releases/download/${channel.tag}/"
        return when (source) {
            UpdateSource.MIRROR -> UpdateConfig.MIRROR_PREFIX + release
            UpdateSource.DIRECT, UpdateSource.OSS -> release
        }
    }

    /** 内核 V1 不走 OSS：镜像 / 直连互为兜底。 */
    fun chainFor(preferred: UpdateSource): List<UpdateSource> = when (preferred) {
        UpdateSource.DIRECT -> listOf(UpdateSource.DIRECT, UpdateSource.MIRROR)
        UpdateSource.MIRROR -> listOf(UpdateSource.MIRROR, UpdateSource.DIRECT)
        // OSS 不存内核，按「仓库优先」回落：直连 → 镜像
        UpdateSource.OSS -> listOf(UpdateSource.DIRECT, UpdateSource.MIRROR)
    }

    fun manifestUrl(channel: KernelChannel, source: UpdateSource): String =
        manifestBase(channel, source) + MANIFEST_NAME

    fun assetUrl(manifest: KernelManifest, channel: KernelChannel, source: UpdateSource): String =
        manifestBase(channel, source) + manifest.assetName
}
