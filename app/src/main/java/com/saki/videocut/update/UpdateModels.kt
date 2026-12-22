package com.saki.videocut.update

/**
 * 已通过 schema 2 清单验签的更新信息：所有字段都来自已签名的 payload，
 * 不使用 version.json 顶层旧字段（顶层仅供 <= 2.1.2 客户端解析）。
 *
 * [assetName] 只允许安全文件名（见 [UpdateConfig.requireAssetName]）；下载地址由
 * 实际更新源 base + assetName 重拼，不再保存/信任清单顶层的 apkUrl。
 */
data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val assetName: String,
    val sha256: String,
    val size: Long,
    val changelog: String,
    val force: Boolean
)

/**
 * 更新相关错误码（[UpdateException.code]）。
 * HTTP 错误仍直接使用 HTTP 状态码（> 0）；下面这些从 1001 起，避免与 HTTP 冲突。
 */
object UpdateErrorCode {
    /** version.json 响应为空 */
    const val MANIFEST_EMPTY = 1001

    /** 清单不是合法 JSON */
    const val MANIFEST_PARSE = 1002

    /** 清单根节点不是对象，或 schema 缺失/不是 2 */
    const val MANIFEST_SCHEMA = 1003

    /** keyId 缺失、不是字符串或不在信任列表 */
    const val MANIFEST_KEY_ID = 1004

    /** 缺 sig 或 sig 为空 */
    const val MANIFEST_UNSIGNED = 1005

    /** sig 不是合法 Base64/DER，或签名校验失败（payload 被篡改 / 公钥不匹配） */
    const val MANIFEST_SIGNATURE = 1006

    /** payload 缺失、不是字符串、不是合法 JSON 对象 */
    const val MANIFEST_PAYLOAD = 1007

    /** payload 必填字段缺失或非法（版本号 / sha256 / size / 文本类型等） */
    const val MANIFEST_FIELD = 1008

    /** assetName 不是安全文件名（路径分隔符 / 非 .apk / 非 saki-PocketKit-* 等） */
    const val MANIFEST_ASSET_NAME = 1009

    /** 版本不比当前 BuildConfig.VERSION_CODE 新，拒绝下载 */
    const val VERSION_NOT_NEWER = 1010

    /** 签名轮换校验未通过（API < 28 / 缺合法 v3 lineage / 候选不是新证书等），需卸载重装 */
    const val SIGNATURE_ROTATION = 1011

    /** 候选 APK 当前签名者不在允许集合，或与已安装应用不一致 */
    const val SIGNATURE_MISMATCH = 1012

    /** 读不到已安装应用或候选包的签名（保守拒绝） */
    const val SIGNATURE_UNREADABLE = 1013

    /** 下载完成的文件长度与已签名 payload.size 不一致 */
    const val DOWNLOAD_SIZE_MISMATCH = 1014
}

class UpdateException(message: String, val code: Int = -1) : Exception(message)

/**
 * 签名证书状态（纯 JVM 可测）：
 * - [current]：**当前**签名证书 SHA-256（API 28+ 取 apkContentsSigners，低版本取 signatures）；
 * - [lineage]：APK Signature Scheme v3 轮换历史（旧 -> 新，最后一个是当前证书），
 *   由 signingCertificateHistory 提供，仅用于轮换校验，不能当作当前签名集合。
 */
internal data class SignerState(
    val current: List<String>,
    val lineage: List<String> = emptyList()
)
