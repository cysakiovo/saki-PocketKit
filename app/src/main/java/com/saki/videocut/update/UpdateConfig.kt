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

    /**
     * 资产文件名约定（schema 2 起由已签名 payload.assetName 给出）：
     * 仓库（镜像 / 直连）实际资产是 saki-PocketKit-<...>.apk；
     * 阿里云 OSS 上传时把 .apk 换成 .zip（默认公网域名禁止分发 .apk，400
     * ApkDownloadForbidden，见 DECISIONS.md D-16），下载地址按实际源重拼。
     */
    private const val ASSET_SUFFIX_APK = ".apk"
    private const val ASSET_SUFFIX_OSS = ".zip"

    /** 资产名只允许 saki-PocketKit-<ASCII 安全字符>.apk；禁止路径分隔符、..、空白和控制字符。 */
    private val ASSET_NAME_RE = Regex("^saki-PocketKit-[A-Za-z0-9][A-Za-z0-9._-]*\\.apk$")
    private const val ASSET_NAME_MAX = 128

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
     * 校验并返回安全的 APK 资产名（payload.assetName）。
     * 仅允许 `saki-PocketKit-<ASCII>.apk`，禁止路径分隔符、`..`、空白、控制字符；
     * 非法抛 [UpdateException]（[UpdateErrorCode.MANIFEST_ASSET_NAME]）。
     */
    fun requireAssetName(raw: String): String {
        val name = raw.trim()
        val valid = name.length in 1..ASSET_NAME_MAX &&
            !name.contains("..") &&
            ASSET_NAME_RE.matches(name)
        if (!valid) {
            throw UpdateException(
                UpdateManager.str(R.string.vm_update_err_field_invalid, "assetName", name.take(64)),
                UpdateErrorCode.MANIFEST_ASSET_NAME
            )
        }
        return name
    }

    /**
     * 指定源实际下载的文件名：
     * - 仓库（镜像 / 直连）：payload.assetName 原样（.apk）；
     * - OSS：把 .apk 换成 .zip（对象键/URL 用 .zip，payload.assetName 仍保持 .apk）。
     *
     * 不再按 versionName 拼 `-debug` 文件名，也不使用清单顶层 apkUrl。
     */
    fun fileNameFor(source: UpdateSource, assetName: String): String {
        val safe = requireAssetName(assetName)
        return if (source == UpdateSource.OSS) {
            safe.removeSuffix(ASSET_SUFFIX_APK) + ASSET_SUFFIX_OSS
        } else {
            safe
        }
    }

    /** 指定源的安装包地址：base + [fileNameFor]（换源必须重拼，不读取顶层 apkUrl） */
    fun apkUrlOf(source: UpdateSource, assetName: String): String =
        baseOf(source) + fileNameFor(source, assetName)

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
}
