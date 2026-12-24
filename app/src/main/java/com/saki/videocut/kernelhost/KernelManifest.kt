package com.saki.videocut.kernelhost

import com.google.gson.JsonParser

/** 内核更新相关错误码；由 UI 层映射成当前语言的文案。 */
enum class KernelError {
    NETWORK,
    NO_SOURCE,
    BAD_MANIFEST,
    VERIFY_FAILED,
    SIGNATURE_FAILED,
    DISK,
    INCOMPATIBLE_API,
    NEEDS_APP_UPGRADE,
    UNKNOWN
}

class KernelUpdateException(
    val error: KernelError,
    val detail: String = ""
) : Exception(detail.ifBlank { error.name })

/** GitHub Release 上 kernel.json 的解析结果。 */
data class KernelManifest(
    val schema: Int,
    val channel: String,
    val versionName: String,
    val versionCode: Int,
    val apiVersion: Int,
    val minAppVersionCode: Int,
    val assetName: String,
    val size: Long,
    val sha256: String,
    val publishedAt: String,
    val changelog: String
)

object KernelManifestParser {
    private const val SCHEMA = 1
    private val SHA_RE = Regex("^[0-9a-fA-F]{64}$")
    private val ASSET_RE = Regex("^[A-Za-z0-9._-]{1,96}\\.apk$")

    fun parse(text: String): KernelManifest {
        val root = try {
            JsonParser.parseString(text).asJsonObject
        } catch (e: Exception) {
            throw KernelUpdateException(KernelError.BAD_MANIFEST, "json")
        }
        fun str(name: String): String {
            val e = root.get(name)
            if (e == null || !e.isJsonPrimitive || !e.asJsonPrimitive.isString) {
                throw KernelUpdateException(KernelError.BAD_MANIFEST, name)
            }
            return e.asString.trim()
        }
        fun strOrEmpty(name: String): String {
            val e = root.get(name) ?: return ""
            if (!e.isJsonPrimitive || !e.asJsonPrimitive.isString) return ""
            return e.asString.trim()
        }
        fun int(name: String): Int {
            val e = root.get(name)
            if (e == null || !e.isJsonPrimitive || !e.asJsonPrimitive.isNumber) {
                throw KernelUpdateException(KernelError.BAD_MANIFEST, name)
            }
            return try {
                e.asInt
            } catch (x: Exception) {
                throw KernelUpdateException(KernelError.BAD_MANIFEST, name)
            }
        }
        fun long(name: String): Long {
            val e = root.get(name)
            if (e == null || !e.isJsonPrimitive || !e.asJsonPrimitive.isNumber) {
                throw KernelUpdateException(KernelError.BAD_MANIFEST, name)
            }
            return try {
                e.asLong
            } catch (x: Exception) {
                throw KernelUpdateException(KernelError.BAD_MANIFEST, name)
            }
        }

        val schema = int("schema")
        val channel = str("channel")
        val versionName = str("versionName")
        val versionCode = int("versionCode")
        val apiVersion = int("apiVersion")
        val minAppVersionCode = int("minAppVersionCode")
        val assetName = str("assetName")
        val size = long("size")
        val sha256 = str("sha256")
        val publishedAt = strOrEmpty("publishedAt")
        val changelog = strOrEmpty("changelog")

        if (schema != SCHEMA) throw KernelUpdateException(KernelError.BAD_MANIFEST, "schema")
        if (channel != "stable" && channel != "preview") throw KernelUpdateException(KernelError.BAD_MANIFEST, "channel")
        if (versionName.isEmpty()) throw KernelUpdateException(KernelError.BAD_MANIFEST, "versionName")
        if (versionCode <= 0) throw KernelUpdateException(KernelError.BAD_MANIFEST, "versionCode")
        if (apiVersion <= 0) throw KernelUpdateException(KernelError.BAD_MANIFEST, "apiVersion")
        if (minAppVersionCode < 0) throw KernelUpdateException(KernelError.BAD_MANIFEST, "minAppVersionCode")
        if (!ASSET_RE.matches(assetName)) throw KernelUpdateException(KernelError.BAD_MANIFEST, "assetName")
        if (size <= 0L) throw KernelUpdateException(KernelError.BAD_MANIFEST, "size")
        if (!SHA_RE.matches(sha256)) throw KernelUpdateException(KernelError.BAD_MANIFEST, "sha256")

        return KernelManifest(
            schema = schema,
            channel = channel,
            versionName = versionName,
            versionCode = versionCode,
            apiVersion = apiVersion,
            minAppVersionCode = minAppVersionCode,
            assetName = assetName,
            size = size,
            sha256 = sha256,
            publishedAt = publishedAt,
            changelog = changelog
        )
    }
}

/** 一次内核检查的结论：先判定「是否更新」，再判定「新包是否兼容」。 */
sealed interface KernelUpdateCheck {
    /** 内核渠道没有比本机内置 / 已生效 / 待生效更新的版本（不兼容的旧包也算这一档）。 */
    data object UpToDate : KernelUpdateCheck

    /** 有更新的兼容版本可以下载。 */
    data class Available(val manifest: KernelManifest) : KernelUpdateCheck

    /** 有更新，但新包要求更高版本的 API 或 App。 */
    data class Incompatible(val error: KernelError) : KernelUpdateCheck
}

object KernelRules {
    /** 只有比内置 / 当前生效 / 已下载待生效都新的版本才需要下载。 */
    fun isNewer(manifest: KernelManifest, builtinCode: Int, activeCode: Int = 0, pendingCode: Int = 0): Boolean =
        manifest.versionCode > maxOf(builtinCode, activeCode, pendingCode)

    fun compatError(manifest: KernelManifest, apiVersion: Int, appVersionCode: Int): KernelError? = when {
        manifest.apiVersion != apiVersion -> KernelError.INCOMPATIBLE_API
        manifest.minAppVersionCode > appVersionCode -> KernelError.NEEDS_APP_UPGRADE
        else -> null
    }

    /**
     * 更新判定的唯一顺序：先看是否更新，再看兼容性。
     *
     * 渠道上残留一个 API 更旧、版本号也更旧的 manifest（例如稳定通道还停在 1.0.0 / API 1）时，
     * 它对本机不是「不兼容的更新」，只是已经落后于内置内核的旧包，应显示「已是最新」而不是报错。
     * 只有确实更新的包才需要检查 API / 最低 App 版本。
     */
    fun check(
        manifest: KernelManifest,
        builtinCode: Int,
        activeCode: Int = 0,
        pendingCode: Int = 0,
        apiVersion: Int,
        appVersionCode: Int
    ): KernelUpdateCheck {
        if (!isNewer(manifest, builtinCode, activeCode, pendingCode)) {
            return KernelUpdateCheck.UpToDate
        }
        compatError(manifest, apiVersion, appVersionCode)?.let {
            return KernelUpdateCheck.Incompatible(it)
        }
        return KernelUpdateCheck.Available(manifest)
    }
}
