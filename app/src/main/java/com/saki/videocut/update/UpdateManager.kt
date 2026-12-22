package com.saki.videocut.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.core.content.FileProvider
import com.google.gson.JsonObject
import com.saki.videocut.BuildConfig
import com.saki.videocut.R
import com.saki.videocut.util.LocaleManager
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/**
 * 应用内更新：拉取签名清单 -> 验签并解析 payload -> 下载 APK -> 校验 SHA-256 ->
 * 当前签名者一致性 / v3 轮换校验 -> 生成安装 Intent。
 * 只做数据与文件层，不做任何 UI、不弹 Toast、不读 BuildConfig 以外的项目配置。
 *
 * schema 2 清单（见 [UpdateManifest]）的签名对象是 payload 原始字节；验签通过后
 * 只信任 payload，顶层旧字段只给 <= 2.1.2 客户端。SHA-256 与安装包来自同一更新源，
 * 只能防传输损坏；来源真实性由清单签名保证，安装前仍做当前签名者 / 轮换校验，
 * 最终由系统安装器做签名校验。
 */
object UpdateManager {

    private const val UPDATE_DIR = "update"
    private const val APK_SUFFIX = ".apk"
    private const val PART_SUFFIX = ".part"
    private const val APK_MIME = "application/vnd.android.package-archive"
    private const val BUFFER_SIZE = 64 * 1024

    private val HEX_CHARS = "0123456789abcdef".toCharArray()
    private val SHA256_RE = Regex("^[0-9a-fA-F]{64}$")

    /** 由 AppViewModel 初始化时注入；单测等拿不到 Context 的场景保持 null，文案退化为空串。 */
    private var appContext: Context? = null

    /** 注入应用 Context，供异常文案按当前语言取资源。 */
    fun attach(context: Context) {
        appContext = context.applicationContext
    }

    /** 按当前应用语言取字符串资源；未注入 Context 时返回空串（不抛异常）。 */
    internal fun str(@StringRes res: Int, vararg args: Any): String {
        val base = appContext ?: return ""
        val ctx = runCatching { LocaleManager.wrap(base) }.getOrDefault(base)
        return runCatching {
            if (args.isEmpty()) ctx.getString(res) else ctx.getString(res, *args)
        }.getOrDefault("")
    }

    /** 更新源展示名（本地化）。 */
    private fun sourceLabel(source: UpdateSource): String = str(source.labelRes)

    /** 更新专用客户端，独立于 bili / extract 包的客户端 */
    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    // ---------- 首选源（持久化） ----------

    /** 读用户选的首选更新源；没记录或记录非法都回落国内镜像 */
    fun preferredSource(context: Context): UpdateSource =
        UpdateSource.fromId(cooldownPrefs(context).getString(KEY_SOURCE, UpdateSource.MIRROR.id))

    /** 写首选更新源；commit() 立即落盘 */
    fun setPreferredSource(context: Context, source: UpdateSource) {
        cooldownPrefs(context).edit().putString(KEY_SOURCE, source.id).commit()
    }

    // ---------- 版本信息 ----------

    /**
     * GET 指定源的 version.json 并验签解析（schema 2）；
     * HTTP 非 2xx / 缺信封 / 坏签名 / 未知 keyId / schema 非 2 / payload 字段非法都抛 [UpdateException]
     * （由 [fetchVersionAuto] 捕获后按 [UpdateConfig.chainFor] 回落下一个源）。
     * 只接受 versionCode > 当前 BuildConfig.VERSION_CODE 的版本这一检查在 UI（isNewer）与
     * [download] 入口做；这里返回已验证的 payload 信息供 UI 展示「已是最新」。
     * OSS 未配置时直接抛「更新服务未配置」。
     */
    suspend fun fetchVersionFrom(source: UpdateSource): UpdateInfo = withContext(Dispatchers.IO) {
        val scope = this
        if (source == UpdateSource.OSS && !UpdateConfig.isConfigured) {
            throw UpdateException(str(R.string.vm_update_err_no_host))
        }
        val url = UpdateConfig.versionUrlOf(source)
        val request = try {
            Request.Builder().url(url).get().build()
        } catch (e: IllegalArgumentException) {
            throw UpdateException(str(R.string.vm_update_err_bad_url, url))
        }
        val json = try {
            executeCancellable(request) { response ->
                if (!response.isSuccessful) {
                    throw UpdateException(str(R.string.vm_update_err_check_http, response.code), response.code)
                }
                response.body?.string() ?: throw UpdateException(str(R.string.vm_update_err_check_empty))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UpdateException) {
            throw e
        } catch (e: IOException) {
            scope.ensureActive()
            throw UpdateException(str(R.string.vm_update_err_check_reason, e.message ?: e.javaClass.simpleName))
        }
        parseVersionJson(json)
    }

    /**
     * 按 [UpdateConfig.chainFor] 逐源尝试 version.json，成功即返回 (版本信息, 实际成功的源)。
     * 全部失败抛 [UpdateException]，消息里列出试过的源与各自的错误。
     */
    suspend fun fetchVersionAuto(preferred: UpdateSource): Pair<UpdateInfo, UpdateSource> {
        val chain = UpdateConfig.chainFor(preferred)
        if (chain.isEmpty()) throw UpdateException(str(R.string.vm_update_err_no_source))
        val errors = ArrayList<String>()
        for (source in chain) {
            try {
                return fetchVersionFrom(source) to source
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errors.add(str(R.string.vm_update_err_source_failed, sourceLabel(source), e.message ?: e.javaClass.simpleName))
            }
        }
        throw UpdateException(
            str(R.string.vm_update_err_check_tried, chain.joinToString(str(R.string.vm_sep_enum)) { sourceLabel(it) }, errors.joinToString(str(R.string.vm_sep_items)))
        )
    }

    /** 兼容旧调用：按默认首选源（国内镜像）自动回落 */
    suspend fun fetchVersion(): UpdateInfo = fetchVersionAuto(UpdateSource.MIRROR).first

    /** 兼容旧调用：按持久化的首选源自动回落 */
    suspend fun fetchVersion(context: Context): UpdateInfo =
        fetchVersionAuto(preferredSource(context)).first

    /**
     * 解析并验签 schema 2 的 version.json（格式见 [UpdateManifest]）。
     * 先校验信封（schema=2 / keyId 在信任列表 / payload 与 sig 存在）并用固定公钥验签，
     * 验签通过后只解析 payload 字段；顶层 versionCode/apkUrl/sha256 等旧字段一律忽略。
     * 缺信封、坏签名、未知 keyId、schema 非 2、payload 字段非法都抛 [UpdateException]。
     */
    internal fun parseVersionJson(json: String): UpdateInfo =
        parseVersionJsonWithKeys(json, UpdateManifest.TRUSTED_KEYS)

    /**
     * 单测注入临时信任密钥用（keyId -> PEM 公钥）；生产只应走 [parseVersionJson]。
     * 未知 keyId 不参与验签，直接拒绝。
     */
    internal fun parseVersionJsonWithKeys(json: String, trustedKeys: Map<String, String>): UpdateInfo {
        if (json.isBlank()) {
            throw UpdateException(str(R.string.vm_update_err_version_empty), UpdateErrorCode.MANIFEST_EMPTY)
        }
        val root = try {
            JsonParser.parseString(json)
        } catch (e: Exception) {
            throw UpdateException(
                str(R.string.vm_update_err_version_parse, e.message ?: e.javaClass.simpleName),
                UpdateErrorCode.MANIFEST_PARSE
            )
        }
        if (root == null || !root.isJsonObject) {
            throw UpdateException(
                str(R.string.vm_update_err_version_not_object),
                UpdateErrorCode.MANIFEST_SCHEMA
            )
        }
        val obj = root.asJsonObject

        val schemaPrim = primitive(obj, "schema", UpdateErrorCode.MANIFEST_SCHEMA)
        if (schemaPrim == null || !schemaPrim.isNumber ||
            schemaPrim.asString.trim().toIntOrNull() != UpdateManifest.SCHEMA
        ) {
            throw UpdateException(str(R.string.vm_update_err_manifest_schema), UpdateErrorCode.MANIFEST_SCHEMA)
        }

        val keyIdPrim = primitive(obj, "keyId", UpdateErrorCode.MANIFEST_KEY_ID)
        val keyId = if (keyIdPrim != null && keyIdPrim.isString) keyIdPrim.asString.trim() else ""
        val publicKeyPem = trustedKeys[keyId]
        if (keyId.isEmpty() || publicKeyPem == null) {
            throw UpdateException(str(R.string.vm_update_err_manifest_key_id), UpdateErrorCode.MANIFEST_KEY_ID)
        }

        val payloadPrim = primitive(obj, "payload", UpdateErrorCode.MANIFEST_PAYLOAD)
        if (payloadPrim == null || !payloadPrim.isString) {
            throw UpdateException(str(R.string.vm_update_err_manifest_payload), UpdateErrorCode.MANIFEST_PAYLOAD)
        }
        val payload = payloadPrim.asString
        if (payload.isBlank()) {
            throw UpdateException(str(R.string.vm_update_err_manifest_payload), UpdateErrorCode.MANIFEST_PAYLOAD)
        }

        val sigPrim = primitive(obj, "sig", UpdateErrorCode.MANIFEST_UNSIGNED)
        val sig = if (sigPrim != null && sigPrim.isString) sigPrim.asString.trim() else ""
        if (sig.isEmpty()) {
            throw UpdateException(str(R.string.vm_update_err_manifest_unsigned), UpdateErrorCode.MANIFEST_UNSIGNED)
        }
        if (!UpdateManifest.verifySha256Ecdsa(payload, sig, publicKeyPem)) {
            throw UpdateException(str(R.string.vm_update_err_manifest_signature), UpdateErrorCode.MANIFEST_SIGNATURE)
        }
        return parsePayloadJson(payload)
    }

    /** 解析已验签的 payload；字段缺失 / 非法抛 [UpdateException]。 */
    private fun parsePayloadJson(payload: String): UpdateInfo {
        val root = try {
            JsonParser.parseString(payload)
        } catch (e: Exception) {
            throw UpdateException(str(R.string.vm_update_err_manifest_payload), UpdateErrorCode.MANIFEST_PAYLOAD)
        }
        if (root == null || !root.isJsonObject) {
            throw UpdateException(str(R.string.vm_update_err_manifest_payload), UpdateErrorCode.MANIFEST_PAYLOAD)
        }
        val obj = root.asJsonObject

        val versionCode = requireInt(obj, "versionCode", UpdateErrorCode.MANIFEST_FIELD)
        if (versionCode <= 0) {
            throw UpdateException(
                str(R.string.vm_update_err_bad_version_code, versionCode),
                UpdateErrorCode.MANIFEST_FIELD
            )
        }

        val versionName = requireString(obj, "versionName", UpdateErrorCode.MANIFEST_FIELD)
        if (versionName.length > 64 || versionName.any { it.isISOControl() || it.isWhitespace() }) {
            throw UpdateException(
                str(R.string.vm_update_err_field_invalid, "versionName", versionName.take(64)),
                UpdateErrorCode.MANIFEST_FIELD
            )
        }

        // assetName 只允许安全文件名；非法即拒绝（解析和下载路径都会校验）。
        val assetName = UpdateConfig.requireAssetName(
            requireString(obj, "assetName", UpdateErrorCode.MANIFEST_ASSET_NAME)
        )

        val shaRaw = requireString(obj, "sha256", UpdateErrorCode.MANIFEST_FIELD)
        if (!SHA256_RE.matches(shaRaw)) {
            throw UpdateException(
                str(R.string.vm_update_err_field_invalid, "sha256", shaRaw.take(64)),
                UpdateErrorCode.MANIFEST_FIELD
            )
        }
        val sha256 = shaRaw.lowercase()

        val size = requireLong(obj, "size", UpdateErrorCode.MANIFEST_FIELD)
        if (size <= 0L) {
            throw UpdateException(
                str(R.string.vm_update_err_bad_size, size),
                UpdateErrorCode.MANIFEST_FIELD
            )
        }
        val changelog = optionalString(obj, "changelog", "", UpdateErrorCode.MANIFEST_FIELD)
        val force = optionalBoolean(obj, "force", false, UpdateErrorCode.MANIFEST_FIELD)

        return UpdateInfo(
            versionCode = versionCode,
            versionName = versionName,
            assetName = assetName,
            sha256 = sha256,
            size = size,
            changelog = changelog,
            force = force
        )
    }

    // ---------- 下载 ----------

    /** 断点续传决策：已有 .part 长度 + 响应码 -> 怎么写 */
    internal enum class ResumeAction {
        /** 206：服务端支持 Range，保留已有字节追加写 */
        APPEND,

        /** 200：服务端不支持 Range，截断重写 */
        TRUNCATE,

        /** 416 且长度已等于期望总长：视为已下完 */
        COMPLETE,

        /** 416 但长度对不上：删掉 .part 从头重来 */
        RESTART
    }

    internal data class ResumePlan(val action: ResumeAction, val startAt: Long)

    /**
     * 纯函数：已有 .part 长度 + 响应码 + 期望总长 -> 续传方案。
     * existing <= 0 一律整包写（截断）；206 追加；200 截断重写；
     * 416 时长度等于期望总长视为已下完，否则删 .part 重来。
     */
    internal fun resumePlan(existing: Long, code: Int, expected: Long): ResumePlan = when {
        existing <= 0L -> ResumePlan(ResumeAction.TRUNCATE, 0L)
        code == 206 -> ResumePlan(ResumeAction.APPEND, existing)
        code == 200 -> ResumePlan(ResumeAction.TRUNCATE, 0L)
        code == 416 && expected > 0L && existing == expected -> ResumePlan(ResumeAction.COMPLETE, existing)
        else -> ResumePlan(ResumeAction.RESTART, 0L)
    }

    private enum class AttemptResult {
        /** .part 已写完 */
        DONE,

        /** 416 长度对不上：删 .part 后不带 Range 重来 */
        RETRY_FRESH
    }

    /**
     * 下载安装包到 cacheDir/update/<payload.assetName>（先写 .part，校验通过再改名）。
     *
     * 地址按源拼：每个源都用 [UpdateConfig.apkUrlOf]（base + payload.assetName；仓库是 .apk，
     * OSS 把 .apk 换成 .zip，见 DECISIONS.md D-16）；不使用清单顶层 apkUrl，也不按
     * versionName 拼旧式 `-debug` 文件名。
     * 只接受 versionCode 比当前 BuildConfig.VERSION_CODE 新的包（[UpdateErrorCode.VERSION_NOT_NEWER]）。
     *
     * 断点续传：.part 已有内容时带 `Range: bytes=<len>-`；206 追加、200 截断重写、
     * 416 判定是否已下完；某个源失败（IOException / 超时 / 4xx / 5xx）自动换 [UpdateConfig.chainFor]
     * 里下一个源继续，保留 .part 续传；全部失败抛 [UpdateException]（消息里列出试过的源）。
     * 取消（协程取消）同样保留 .part，下次可续传。
     * 写完做 SHA-256 校验；若这次续传过（可能跨源、字节对不上）而校验不符，会删 .part 从头再下一次。
     *
     * @param onProgress (已下载, 总长)；总长优先用 Content-Length + 已有长度，否则用 [UpdateInfo.size]
     * @param onResume 回调续传起点（已下载字节数，0 表示从头）
     * @param onSource 每换到一个源回调一次，用于 UI 显示实际使用的源
     */
    suspend fun download(
        context: Context,
        info: UpdateInfo,
        preferred: UpdateSource,
        onProgress: (Long, Long) -> Unit,
        onResume: (Long) -> Unit = {},
        onSource: (UpdateSource) -> Unit = {}
    ): File = withContext(Dispatchers.IO) {
        val scope = this
        // AppViewModel 的 isNewer 是 UI 展示条件；下载入口再强制一次，拒绝旧包 / 同版本包。
        requireDownloadableVersion(info.versionCode)
        // 来自已验签 payload；下载前再校验一次，并且只拿它拼目标文件名与各源地址。
        val assetName = UpdateConfig.requireAssetName(info.assetName)
        val dir = File(context.cacheDir, UPDATE_DIR)
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw UpdateException(str(R.string.vm_update_err_mkdir, dir.absolutePath))
        }
        val target = File(dir, assetName)
        val part = File(dir, target.name + PART_SUFFIX)
        if (target.exists()) target.delete()

        val chain = UpdateConfig.chainFor(preferred)
        if (chain.isEmpty()) throw UpdateException(str(R.string.vm_update_err_download_no_source))

        val expected = info.sha256.trim()
        if (expected.isEmpty() || !SHA256_RE.matches(expected)) {
            part.delete()
            throw UpdateException(str(R.string.vm_update_err_missing_sha256), UpdateErrorCode.MANIFEST_FIELD)
        }

        var resumedAny = false
        var freshRetry = false
        while (true) {
            val failures = ArrayList<String>()
            var done = false
            for (source in chain) {
                if (done) break
                // 每个源用自己的地址重拼：仓库 .apk / OSS .zip
                val url = UpdateConfig.apkUrlOf(source, assetName)
                onSource(source)
                var allowRange = true
                var attempt = 0
                while (!done && attempt < 2) {
                    attempt++
                    if (part.isFile && part.length() > 0L) resumedAny = true
                    try {
                        when (downloadAttempt(scope, url, part, info.size, allowRange, onProgress, onResume)) {
                            AttemptResult.DONE -> done = true
                            AttemptResult.RETRY_FRESH -> allowRange = false
                        }
                    } catch (e: CancellationException) {
                        // 保留 .part，下次可以续传
                        throw e
                    } catch (e: UpdateException) {
                        failures.add(str(R.string.vm_update_err_source_failed, sourceLabel(source), e.message ?: e.javaClass.simpleName))
                        break
                    } catch (e: IOException) {
                        scope.ensureActive()
                        failures.add(str(R.string.vm_update_err_source_failed, sourceLabel(source), e.message ?: e.javaClass.simpleName))
                        break
                    } catch (e: IllegalArgumentException) {
                        failures.add(str(R.string.vm_update_err_source_bad_url, sourceLabel(source)))
                        break
                    }
                }
            }
            if (!done) {
                throw UpdateException(
                    str(R.string.vm_update_err_download_tried, chain.joinToString(str(R.string.vm_sep_enum)) { sourceLabel(it) }, failures.joinToString(str(R.string.vm_sep_items)))
                )
            }

            val actual = sha256OfFile(part)
            if (actual.equals(expected, ignoreCase = true)) break
            // 续传过的 .part 可能来自另一个源（仓库 .apk 与 OSS .zip 字节不同），删掉从头再来一次
            if (resumedAny && !freshRetry) {
                freshRetry = true
                resumedAny = false
                part.delete()
                continue
            }
            part.delete()
            target.delete()
            throw UpdateException(str(R.string.vm_update_err_sha_mismatch, expected, actual))
        }

        // 已签名 payload.size 与落盘长度核对（SHA-256 已通过时通常必然一致，作为显式防御）。
        val downloadedSize = part.length()
        if (info.size > 0L && downloadedSize != info.size) {
            part.delete()
            target.delete()
            throw UpdateException(
                str(R.string.vm_update_err_sha_mismatch, info.size.toString(), downloadedSize.toString()),
                UpdateErrorCode.DOWNLOAD_SIZE_MISMATCH
            )
        }

        // 安装前签名校验：SHA-256 只能防传输损坏；签名者不一致 / 轮换不合法 / 读不到签名
        // 一律拒绝安装，不给系统安装器弹窗的机会。轮换规则见 [signatureVerdict]。
        when (signatureVerdict(installedSigningState(context), archiveSigningState(context, part))) {
            SignatureVerdict.MATCH -> Unit
            SignatureVerdict.NEEDS_REINSTALL -> {
                part.delete()
                target.delete()
                throw UpdateException(
                    str(R.string.vm_update_err_signature_rotation),
                    UpdateErrorCode.SIGNATURE_ROTATION
                )
            }
            SignatureVerdict.MISMATCH -> {
                part.delete()
                target.delete()
                throw UpdateException(
                    str(R.string.vm_update_err_signature_diff),
                    UpdateErrorCode.SIGNATURE_MISMATCH
                )
            }
            SignatureVerdict.UNKNOWN -> {
                part.delete()
                target.delete()
                throw UpdateException(
                    str(R.string.vm_update_err_signature_unreadable),
                    UpdateErrorCode.SIGNATURE_UNREADABLE
                )
            }
        }

        if (target.exists() && !target.delete()) {
            part.delete()
            throw UpdateException(str(R.string.vm_update_err_replace_failed, target.absolutePath))
        }
        if (!part.renameTo(target)) {
            part.delete()
            throw UpdateException(str(R.string.vm_update_err_save_failed, target.absolutePath))
        }
        target
    }

    /** 单个源的一次请求；按 [resumePlan] 决定追加 / 截断 / 已下完 / 重来 */
    private suspend fun downloadAttempt(
        scope: CoroutineScope,
        url: String,
        part: File,
        expectedSize: Long,
        allowRange: Boolean,
        onProgress: (Long, Long) -> Unit,
        onResume: (Long) -> Unit
    ): AttemptResult {
        val existing = if (part.isFile) part.length() else 0L
        val builder = Request.Builder().url(url)
        if (allowRange && existing > 0L) builder.header("Range", "bytes=" + existing + "-")
        return executeCancellable(builder.get().build()) { response ->
            val code = response.code
            if (code != 200 && code != 206 && code != 416) {
                throw UpdateException(str(R.string.vm_update_err_download_http, code), code)
            }
            when (resumePlan(existing, code, expectedSize).action) {
                ResumeAction.COMPLETE -> {
                    onResume(existing)
                    onProgress(existing, existing)
                    AttemptResult.DONE
                }
                ResumeAction.RESTART -> {
                    part.delete()
                    AttemptResult.RETRY_FRESH
                }
                ResumeAction.APPEND -> {
                    onResume(existing)
                    writeBody(scope, response, part, true, existing, expectedSize, onProgress)
                    AttemptResult.DONE
                }
                ResumeAction.TRUNCATE -> {
                    onResume(0L)
                    writeBody(scope, response, part, false, 0L, expectedSize, onProgress)
                    AttemptResult.DONE
                }
            }
        }
    }

    /** 把响应体写进 .part；[append] 为 true 时在 [startAt] 处追加 */
    private fun writeBody(
        scope: CoroutineScope,
        response: Response,
        part: File,
        append: Boolean,
        startAt: Long,
        expectedSize: Long,
        onProgress: (Long, Long) -> Unit
    ) {
        val body = response.body ?: throw UpdateException(str(R.string.vm_update_err_download_empty))
        val contentLength = body.contentLength()
        val total = if (contentLength > 0L) startAt + contentLength else expectedSize
        var downloaded = startAt
        body.byteStream().use { input ->
            FileOutputStream(part, append).use { output ->
                val buffer = ByteArray(BUFFER_SIZE)
                var pending = 0L
                while (true) {
                    scope.ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    downloaded += read
                    pending += read
                    if (pending >= BUFFER_SIZE) {
                        pending = 0L
                        onProgress(downloaded, total)
                    }
                }
                output.flush()
            }
        }
        onProgress(downloaded, if (total > 0L) total else downloaded)
        if (downloaded <= 0L) throw UpdateException(str(R.string.vm_update_err_download_empty_file))
    }

    /** 删除 cacheDir/update 下所有 .apk / .part（启动时调用） */
    fun cleanupOldApks(context: Context) {
        val dir = File(context.cacheDir, UPDATE_DIR)
        if (!dir.isDirectory) return
        val files = dir.listFiles() ?: return
        // 断点续传要跨会话生效：只保留最近一次未下完的 .part，其余（完整 apk 与更老的 .part）全清
        val newestPart = files
            .filter { it.isFile && it.name.endsWith(PART_SUFFIX, ignoreCase = true) }
            .maxByOrNull { it.lastModified() }
        for (file in files) {
            if (!file.isFile) continue
            val name = file.name
            val isApk = name.endsWith(APK_SUFFIX, ignoreCase = true)
            val isPart = name.endsWith(PART_SUFFIX, ignoreCase = true)
            if (!isApk && !isPart) continue
            if (isPart && file == newestPart) continue
            file.delete()
        }
    }

    // ---------- 安装 ----------

    /** API < 26 恒为 true；否则返回 PackageManager.canRequestPackageInstalls() */
    fun canInstallPackages(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        return context.packageManager.canRequestPackageInstalls()
    }

    /** 安装 APK 的 Intent（FileProvider authority = applicationId + ".fileprovider"） */
    fun installIntent(context: Context, apk: File): Intent {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", apk)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /** 跳转「安装未知来源应用」设置页 */
    fun unknownSourceSettingsIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:" + context.packageName)
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    // ---------- 工具 ----------

    /** SHA-256 的小写十六进制串 */
    fun sha256Hex(bytes: ByteArray): String {
        return toHex(MessageDigest.getInstance("SHA-256").digest(bytes))
    }

    fun isNewer(remoteCode: Int, localCode: Int): Boolean = remoteCode > localCode

    /**
     * 纯函数：下载入口的版本门槛，只接受 versionCode 比当前版本新的清单。
     * 默认取 [BuildConfig.VERSION_CODE]；单测可注入 currentVersionCode 覆盖回滚 / 同版本场景。
     */
    internal fun requireDownloadableVersion(
        versionCode: Int,
        currentVersionCode: Int = BuildConfig.VERSION_CODE
    ) {
        if (!isNewer(versionCode, currentVersionCode)) {
            throw UpdateException(str(R.string.vm_update_err_not_newer), UpdateErrorCode.VERSION_NOT_NEWER)
        }
    }

    // ---------- 安装前签名校验 / 证书轮换 ----------

    /** 旧 debug 证书（ci/debug.keystore）SHA-256；线上 <= 2.1.2 使用。 */
    const val LEGACY_DEBUG_CERT_SHA256 =
        "b26ca3d5817c4515891eaaede89b622cb1cd8e3f4555b4462320b7a60a94e295"

    /** 新 release 证书 SHA-256；2.1.3 过渡起使用。 */
    const val NEW_RELEASE_CERT_SHA256 =
        "2d8cb50f72baf4e4de0092c79f9132c4a430a2b19ec664272cd57d99c303e137"

    /**
     * 允许的“候选当前签名者”集合：旧 debug 证书 或 新 release 证书。
     *
     * 注意：2.2.0 起也不能把它收紧成只含新证书。为了 Android 7/8 仍能安装/运行，带 v3 轮换的 APK
     * 在 API<28 上会验证到旧证书的 v2 签名；若删除 legacy，7/8 后续应用内更新会被误拒。
     * Android 9+ 的安全由轮换规则保证：安装者已是新证书时，旧证书候选会因“签名者不同且候选不是
     * 新证书”返回 NEEDS_REINSTALL，保留 legacy 在集合中不会让旧证书覆盖新安装。
     */
    internal val ALLOWED_SIGNER_SHA256: Set<String> =
        setOf(LEGACY_DEBUG_CERT_SHA256, NEW_RELEASE_CERT_SHA256)

    /**
     * 签名比对结论：
     * - MATCH：当前签名者一致，或合法的旧→新 v3 轮换；
     * - MISMATCH：候选当前签名者不在允许集合（未知证书等）；
     * - NEEDS_REINSTALL：当前签名者不同但轮换不合法（API<28 / 缺 lineage / 候选不是新证书 /
     *   多签名者变化），需卸载重装（[UpdateErrorCode.SIGNATURE_ROTATION]）；
     * - UNKNOWN：任一侧读不到当前签名者（保守拒绝）。
     */
    internal enum class SignatureVerdict { MATCH, MISMATCH, NEEDS_REINSTALL, UNKNOWN }

    /**
     * 纯函数：校验「已安装应用」与「下载到的新包」的当前签名者，以及候选包的 v3 轮换历史。
     *
     * 规则（2.1.3 过渡版）：
     * 1. [SignerState.current] 必须是当前签名者（API 28+ 取 apkContentsSigners，低版本取
     *    signatures）；**不能**拿 signingCertificateHistory 当成“当前签名集合”。大小写、
     *    顺序、重复项不影响当前集合比较。
     * 2. 候选当前签名者必须全部属于 [allowedSigners]（过渡期为 {legacy, new}）。
     * 3. 两侧当前签名者集合相同 -> MATCH（旧证书直接签 / 新证书直接签都走这里）。
     * 4. 集合不同 -> 只允许单签名者旧→新轮换，且必须同时满足：
     *    - sdkInt >= 28（Build.VERSION_CODES.P，APK Signature Scheme v3 才可用）；
     *    - 候选当前签名者是 [NEW_RELEASE_CERT_SHA256]；
     *    - 候选 v3 轮换历史（lineage，旧→新）最后一项是当前新证书，且包含安装者当前证书。
     *    任一不满足返回 NEEDS_REINSTALL（API<28 或缺少合法 lineage 一律拒绝）。
     * 5. 多签名者之间发生变化不做轮换，返回 NEEDS_REINSTALL。
     *
     * [sdkInt] 可注入，方便纯 JVM 单测覆盖 API 27 / 28 分支。
     */
    internal fun signatureVerdict(
        installed: SignerState,
        candidate: SignerState,
        sdkInt: Int = Build.VERSION.SDK_INT,
        allowedSigners: Set<String> = ALLOWED_SIGNER_SHA256
    ): SignatureVerdict {
        val inst = normalizeSignerSet(installed.current)
        val cand = normalizeSignerSet(candidate.current)
        if (inst.isEmpty() || cand.isEmpty()) return SignatureVerdict.UNKNOWN

        val allowed = allowedSigners.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        if (cand.any { it !in allowed }) return SignatureVerdict.MISMATCH

        // 当前签名者集合相同：不需要轮换（旧证书直接签、新证书直接签都允许）。
        if (inst == cand) return SignatureVerdict.MATCH

        // 当前签名者不同：只支持单签名者 -> 新 release 证书的 v3 轮换。
        if (inst.size != 1 || cand.size != 1) return SignatureVerdict.NEEDS_REINSTALL
        if (sdkInt < Build.VERSION_CODES.P) return SignatureVerdict.NEEDS_REINSTALL

        val installedSigner = inst.single()
        val candidateSigner = cand.single()
        if (candidateSigner != NEW_RELEASE_CERT_SHA256) return SignatureVerdict.NEEDS_REINSTALL

        val lineage = candidate.lineage
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
        // 合法 v3 轮换：历史必须包含安装者当前证书，且当前（最后一项）是候选新证书。
        if (lineage.isEmpty() || lineage.last() != candidateSigner || installedSigner !in lineage) {
            return SignatureVerdict.NEEDS_REINSTALL
        }
        return SignatureVerdict.MATCH
    }

    private fun normalizeSignerSet(raw: List<String>): List<String> =
        raw.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct().sorted()

    /** 下载到的新包的当前签名者 + v3 轮换历史；读不到（包解析失败 / 无权限）返回空状态 */
    private fun archiveSigningState(context: Context, apk: File): SignerState = try {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNATURES)
        }
        signingStateOf(info)
    } catch (t: Throwable) {
        SignerState(emptyList())
    }

    /** 当前已安装应用的当前签名者（轮换历史不参与当前集合比较）；读不到返回空状态 */
    private fun installedSigningState(context: Context): SignerState = try {
        val pm = context.packageManager
        val pkg = context.packageName
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
        }
        signingStateOf(info)
    } catch (t: Throwable) {
        SignerState(emptyList())
    }

    /**
     * 提取当前签名者与轮换历史：
     * - API 28+：当前签名者只看 apkContentsSigners（多签名者即全部当前签名者），
     *   signingCertificateHistory 仅作为 lineage，不参与“当前签名集合”比较；
     * - API < 28：没有 v3 轮换，当前签名者取 signatures，lineage 为空（轮换直接拒绝）。
     */
    @Suppress("DEPRECATION")
    private fun signingStateOf(info: PackageInfo?): SignerState {
        if (info == null) return SignerState(emptyList())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return SignerState(emptyList())
            val current = signingInfo.apkContentsSigners
                ?.map { sha256Hex(it.toByteArray()) }
                ?: emptyList()
            val lineage = if (signingInfo.hasMultipleSigners()) {
                emptyList()
            } else {
                signingInfo.signingCertificateHistory
                    ?.map { sha256Hex(it.toByteArray()) }
                    ?: emptyList()
            }
            return SignerState(current, lineage)
        }
        val signatures = info.signatures?.map { sha256Hex(it.toByteArray()) } ?: emptyList()
        return SignerState(signatures)
    }

    // ---------- 内部实现 ----------

    /** 执行请求并保证响应关闭；协程取消时同步取消底层 Call */
    private suspend fun <T> executeCancellable(request: Request, block: (Response) -> T): T {
        val call = client.newCall(request)
        val handle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        try {
            return call.execute().use(block)
        } finally {
            handle?.dispose()
        }
    }

    private fun sha256OfFile(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return toHex(digest.digest())
    }

    private fun toHex(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            out.append(HEX_CHARS[v ushr 4])
            out.append(HEX_CHARS[v and 0x0F])
        }
        return out.toString()
    }

    private fun primitive(obj: JsonObject, name: String, code: Int = -1): JsonPrimitive? {
        val element = obj.get(name) ?: return null
        if (element.isJsonNull) return null
        if (!element.isJsonPrimitive) {
            throw UpdateException(str(R.string.vm_update_err_field_type, name), code)
        }
        return element.asJsonPrimitive
    }

    private fun requireString(obj: JsonObject, name: String, code: Int = -1): String {
        val prim = primitive(obj, name, code)
            ?: throw UpdateException(str(R.string.vm_update_err_field_missing, name), code)
        val value = prim.asString.trim()
        if (value.isEmpty()) {
            throw UpdateException(str(R.string.vm_update_err_field_empty, name), code)
        }
        return value
    }

    private fun optionalString(obj: JsonObject, name: String, defaultValue: String, code: Int = -1): String {
        val prim = primitive(obj, name, code) ?: return defaultValue
        if (!prim.isString) {
            throw UpdateException(str(R.string.vm_update_err_field_type, name), code)
        }
        return prim.asString
    }

    private fun requireInt(obj: JsonObject, name: String, code: Int = -1): Int {
        val prim = primitive(obj, name, code)
            ?: throw UpdateException(str(R.string.vm_update_err_field_missing, name), code)
        val text = prim.asString.trim()
        return text.toIntOrNull()
            ?: text.toDoubleOrNull()?.let { d ->
                if (d % 1.0 == 0.0 && d >= Int.MIN_VALUE.toDouble() && d <= Int.MAX_VALUE.toDouble()) {
                    d.toInt()
                } else {
                    null
                }
            }
            ?: throw UpdateException(str(R.string.vm_update_err_field_invalid, name, text), code)
    }

    private fun requireLong(obj: JsonObject, name: String, code: Int = -1): Long {
        val prim = primitive(obj, name, code)
            ?: throw UpdateException(str(R.string.vm_update_err_field_missing, name), code)
        val text = prim.asString.trim()
        return text.toLongOrNull()
            ?: text.toDoubleOrNull()?.let { d ->
                if (d % 1.0 == 0.0 && d >= Long.MIN_VALUE.toDouble() && d <= Long.MAX_VALUE.toDouble()) {
                    d.toLong()
                } else {
                    null
                }
            }
            ?: throw UpdateException(str(R.string.vm_update_err_field_invalid, name, text), code)
    }

    private fun optionalBoolean(obj: JsonObject, name: String, defaultValue: Boolean, code: Int = -1): Boolean {
        val prim = primitive(obj, name, code) ?: return defaultValue
        if (prim.isBoolean) return prim.asBoolean
        if (prim.isString) {
            return when (prim.asString.trim().lowercase()) {
                "true" -> true
                "false" -> false
                else -> throw UpdateException(
                    str(R.string.vm_update_err_field_invalid, name, prim.asString),
                    code
                )
            }
        }
        throw UpdateException(str(R.string.vm_update_err_field_invalid, name, prim.asString), code)
    }
}

private const val COOLDOWN_PREFS = "saki_update"
private const val KEY_SOURCE = "source"
private const val KEY_CHECKED_VERSION = "checked_version_code"
private const val KEY_CHECKED_AT = "checked_at"
private const val KEY_CHECKED_SOURCE = "checked_source"

/**
 * 检查更新的冷却判定（纯逻辑，不碰 Context，方便单测）。
 *
 * 1.0.1 起按更新源区分：
 * - 仓库路线（GitHub 直连 / 国内镜像）：不设冷却（[REPO_COOLDOWN_MS] = 0）；
 * - 阿里云 OSS：试用有读取次数限制，24 小时内不重复请求（[OSS_COOLDOWN_MS]）。
 *
 * 记录里还要存「上次实际用到的源」：只有上次真的打了 OSS 才冷却，
 * 仓库路线永远不冷却。升级到新版本后自动重置。
 */
object UpdateCooldown {

    /** 旧版统一冷却（12 小时），保留给纯函数默认值与旧单测 */
    const val COOLDOWN_MS: Long = 12L * 60 * 60 * 1000

    /** 仓库路线（镜像 / 直连）冷却：0 = 不设冷却 */
    const val REPO_COOLDOWN_MS: Long = 0L

    /** OSS 冷却：24 小时 */
    const val OSS_COOLDOWN_MS: Long = 24L * 60 * 60 * 1000

    /** 某个源该冷却多久 */
    fun cooldownMsOf(source: UpdateSource?): Long =
        if (source == UpdateSource.OSS) OSS_COOLDOWN_MS else REPO_COOLDOWN_MS

    /**
     * 剩余冷却毫秒；0 表示可以检查。
     * storedVersion != currentVersion 视为未冷却（更新到新版本后自动重置）。
     * 未记录（storedAt <= 0）与时钟回拨（now < storedAt）都按未冷却处理。
     */
    fun remainingMs(
        storedVersion: Int,
        storedAt: Long,
        currentVersion: Int,
        now: Long,
        cooldownMs: Long = COOLDOWN_MS
    ): Long {
        if (cooldownMs <= 0L) return 0L
        if (storedVersion != currentVersion) return 0L
        if (storedAt <= 0L) return 0L
        val elapsed = now - storedAt
        if (elapsed < 0L) return 0L
        val remaining = cooldownMs - elapsed
        return if (remaining > 0L) remaining else 0L
    }

    /**
     * 按「上次实际用到的源」算剩余冷却。
     * source 为 null（没记录过）视为不冷却。
     */
    fun remainingMsFor(
        source: UpdateSource?,
        storedVersion: Int,
        storedAt: Long,
        currentVersion: Int,
        now: Long
    ): Long = remainingMs(storedVersion, storedAt, currentVersion, now, cooldownMsOf(source))
}

private fun cooldownPrefs(context: Context) =
    context.getSharedPreferences(COOLDOWN_PREFS, Context.MODE_PRIVATE)

/** 距离上次成功检查还剩多少毫秒；0 表示可以检查 */
fun cooldownRemainingMs(context: Context, now: Long = System.currentTimeMillis()): Long {
    val sp = cooldownPrefs(context)
    val storedVersion = sp.getInt(KEY_CHECKED_VERSION, 0)
    val storedAt = sp.getLong(KEY_CHECKED_AT, 0L)
    // 1.0.0 及更早没记源：一律按仓库路线处理（不冷却）
    val storedSource = sp.getString(KEY_CHECKED_SOURCE, null)
        ?.let { id -> UpdateSource.entries.firstOrNull { it.id == id } }
    return UpdateCooldown.remainingMsFor(
        storedSource,
        storedVersion,
        storedAt,
        BuildConfig.VERSION_CODE,
        now
    )
}

/** 记录一次成功检查：当前版本号 + 时间戳；用 commit() 立即落盘 */
/** 记录一次成功的检查；source 是这次实际用到的源（决定后续冷却） */
fun markChecked(
    context: Context,
    source: UpdateSource? = null,
    now: Long = System.currentTimeMillis()
) {
    val editor = cooldownPrefs(context)
        .edit()
        .putInt(KEY_CHECKED_VERSION, BuildConfig.VERSION_CODE)
        .putLong(KEY_CHECKED_AT, now)
    if (source != null) editor.putString(KEY_CHECKED_SOURCE, source.id)
    editor.commit()
}
