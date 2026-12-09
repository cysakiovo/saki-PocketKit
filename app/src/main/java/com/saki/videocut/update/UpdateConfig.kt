package com.saki.videocut.update

import androidx.annotation.StringRes
import com.saki.videocut.BuildConfig
import com.saki.videocut.R

/**
 * 更新源。
 * 仓库（GitHub Release）做主力，阿里云 OSS 做备用（OSS 试用有读取次数限制）。
 * 默认走仓库的国内镜像，点开后可在设置里改成直连或 OSS。
 */
enum class UpdateSource(val id: String, @StringRes val labelRes: Int) {
    /** 仓库的国内镜像（ghfast.top），默认首选 */
    MIRROR("mirror", R.string.vm_update_source_mirror),

    /** GitHub 直连 */
    DIRECT("direct", R.string.vm_update_source_direct),

    /** 阿里云 OSS（备用，试用有读取次数限制） */
    OSS("oss", R.string.vm_update_source_oss);

    /** 展示名：按当前应用语言取资源（未注入 Context 时为空串），兼容既有调用点。 */
    val label: String get() = UpdateManager.str(labelRes)

    companion object {
        /** 按 id 取更新源；id 未知或为 null 一律回落 [MIRROR] */
        fun fromId(id: String?): UpdateSource {
            for (source in entries) {
                if (source.id == id) return source
            }
            return MIRROR
        }
    }
}

object UpdateConfig {
    /** 占位 host：没配 update.host 时用它，isConfigured 会返回 false */
    const val PLACEHOLDER_HOST = "update.example.invalid"

    /** 仓库 owner / repo；安装包与 version.json 放在 releases/latest/download/ 下 */
    const val GITHUB_OWNER = "cysakiovo"
    const val GITHUB_REPO = "saki-PocketKit"

    /** 实测可用的国内镜像前缀（2026-12-06 curl 200，字节数与直连一致） */
    const val MIRROR_PREFIX = "https://ghfast.top/"

    /** 资产文件名前缀 / 构建后缀：与 tools/publish_oss.py 保持一致 */
    private const val ASSET_PREFIX = "saki-PocketKit-"
    private const val ASSET_BUILD = "-debug"

    /** 仓库（镜像 / 直连）资产后缀 */
    private const val ASSET_SUFFIX_APK = ".apk"

    /** 阿里云 OSS 资产后缀：默认公网域名禁止分发 .apk（400 ApkDownloadForbidden，见 DECISIONS.md D-16） */
    private const val ASSET_SUFFIX_OSS = ".zip"

    /** 更新主机：<bucket>.<region>.aliyuncs.com（对象存储） */
    val host: String get() = BuildConfig.UPDATE_HOST

    /** 协议：对象存储用 https（gradle.properties 的 update.scheme） */
    val scheme: String get() = BuildConfig.UPDATE_SCHEME.ifBlank { "https" }

    /** GitHub Release 直连根地址 */
    val githubBase: String
        get() = "https://github.com/" + GITHUB_OWNER + "/" + GITHUB_REPO + "/releases/latest/download/"

    /** 阿里云 OSS 根地址（备用源） */
    val ossBase: String get() = scheme + "://" + host + "/update/"

    /** OSS 是否已配置；没配时 [chainFor] 会把 OSS 从回落链里剔除 */
    val isConfigured: Boolean get() = host.isNotBlank() && host != PLACEHOLDER_HOST

    /** 指定源的根地址 */
    fun baseOf(source: UpdateSource): String = when (source) {
        UpdateSource.MIRROR -> MIRROR_PREFIX + githubBase
        UpdateSource.DIRECT -> githubBase
        UpdateSource.OSS -> ossBase
    }

    /** 指定源的 version.json 地址 */
    fun versionUrlOf(source: UpdateSource): String = baseOf(source) + "version.json"

    /**
     * 指定源的资产文件名：仓库（镜像 / 直连）是 saki-VideoCut-<versionName>-debug.apk，
     * 阿里云 OSS 是 saki-VideoCut-<versionName>-debug.zip —— OSS 默认公网域名禁止分发 .apk
     * （实测 400 ApkDownloadForbidden，见 DECISIONS.md D-16），所以对象键换成 .zip。
     * [versionName] 若已经带 .apk / .zip 后缀（或是完整 URL），直接取末段，避免重复拼前缀。
     */
    fun fileNameOf(source: UpdateSource, versionName: String): String {
        val raw = versionName.trim().substringBefore('?').substringBefore('#').substringAfterLast('/')
        if (raw.isEmpty()) throw UpdateException(UpdateManager.str(R.string.vm_update_err_bad_version_name, versionName))
        if (raw.endsWith(ASSET_SUFFIX_APK, ignoreCase = true) ||
            raw.endsWith(ASSET_SUFFIX_OSS, ignoreCase = true)
        ) {
            return raw
        }
        val suffix = if (source == UpdateSource.OSS) ASSET_SUFFIX_OSS else ASSET_SUFFIX_APK
        return ASSET_PREFIX + raw + ASSET_BUILD + suffix
    }

    /** 指定源的安装包地址：base + [fileNameOf]（按源决定 .apk / .zip，换源必须重拼） */
    fun apkUrlOf(source: UpdateSource, versionName: String): String =
        baseOf(source) + fileNameOf(source, versionName)

    /**
     * 回落链：首选源排第一，其余按「仓库优先、OSS 垫底」补齐。
     * OSS 未配置（[ossConfigured] 为 false）时从链里剔除。
     */
    fun chainFor(preferred: UpdateSource, ossConfigured: Boolean = isConfigured): List<UpdateSource> {
        val order = when (preferred) {
            UpdateSource.MIRROR -> listOf(UpdateSource.MIRROR, UpdateSource.OSS, UpdateSource.DIRECT)
            UpdateSource.DIRECT -> listOf(UpdateSource.DIRECT, UpdateSource.MIRROR, UpdateSource.OSS)
            UpdateSource.OSS -> listOf(UpdateSource.OSS, UpdateSource.MIRROR, UpdateSource.DIRECT)
        }
        return if (ossConfigured) order else order.filter { it != UpdateSource.OSS }
    }

    /** 取 URL path 末段（去掉 query / fragment）；取不到就抛 [UpdateException] */
    fun fileNameOf(apkUrl: String): String {
        val path = apkUrl.trim().substringBefore('?').substringBefore('#')
        val name = path.substringAfterLast('/')
        if (name.isEmpty()) throw UpdateException(UpdateManager.str(R.string.vm_update_err_package_url, apkUrl))
        return name
    }
}
