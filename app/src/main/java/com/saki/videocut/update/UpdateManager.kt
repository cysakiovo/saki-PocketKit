package com.saki.videocut.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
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
 * 应用内更新：拉版本信息 -> 下载 APK -> 校验 SHA-256 -> 校验签名一致性 -> 生成安装 Intent。
 * 只做数据与文件层，不做任何 UI、不弹 Toast、不读 BuildConfig 以外的项目配置。
 *
 * 如实说明：SHA-256 摘要与安装包来自同一个更新源，只能防传输损坏与下载截断，
 * 挡不住「更新源本身被替换」的篡改；真正的防篡改依赖安装前的签名一致性自检
 * （[signatureVerdict]）与系统安装时的签名校验。
 */
object UpdateManager {

    private const val UPDATE_DIR = "update"
    private const val APK_PREFIX = "saki-PocketKit-"
    private const val APK_SUFFIX = ".apk"
    private const val PART_SUFFIX = ".part"
    private const val APK_MIME = "application/vnd.android.package-archive"
    private const val BUFFER_SIZE = 64 * 1024

    private val HEX_CHARS = "0123456789abcdef".toCharArray()
    private val UNSAFE_NAME_CHARS = Regex("[^A-Za-z0-9._-]")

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
     * GET 指定源的 version.json 并解析；
     * HTTP 非 2xx / JSON 缺字段 / 字段非法都抛 [UpdateException]。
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

    /** 解析 version.json；缺字段、类型不对、versionCode <= 0、apkUrl 不以 http 开头都抛 [UpdateException] */
    internal fun parseVersionJson(json: String): UpdateInfo {
        if (json.isBlank()) throw UpdateException(str(R.string.vm_update_err_version_empty))
        val root = try {
            JsonParser.parseString(json)
        } catch (e: Exception) {
            throw UpdateException(str(R.string.vm_update_err_version_parse, e.message ?: e.javaClass.simpleName))
        }
        if (root == null || !root.isJsonObject) {
            throw UpdateException(str(R.string.vm_update_err_version_not_object))
        }
        val obj = root.asJsonObject

        val versionCode = requireInt(obj, "versionCode")
        if (versionCode <= 0) throw UpdateException(str(R.string.vm_update_err_bad_version_code, versionCode))

        val versionName = requireString(obj, "versionName")
        val apkUrl = requireString(obj, "apkUrl")
        if (!apkUrl.startsWith("http", ignoreCase = true)) {
            throw UpdateException(str(R.string.vm_update_err_bad_apk_url))
        }
        val sha256 = requireString(obj, "sha256")
        val size = optionalLong(obj, "size", 0L)
        if (size < 0L) throw UpdateException(str(R.string.vm_update_err_bad_size, size))
        val changelog = optionalString(obj, "changelog", "")
        val force = optionalBoolean(obj, "force", false)

        return UpdateInfo(
            versionCode = versionCode,
            versionName = versionName,
            apkUrl = apkUrl,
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
     * 下载安装包到 cacheDir/update/saki-VideoCut-<versionName>.apk（先写 .part，校验通过再改名）。
     *
     * 地址按源拼：每个源都用 [UpdateConfig.apkUrlOf]（仓库是 .apk，OSS 是 .zip，见 DECISIONS.md D-16），
     * 不沿用 version.json 里那条 apkUrl。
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
        val dir = File(context.cacheDir, UPDATE_DIR)
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw UpdateException(str(R.string.vm_update_err_mkdir, dir.absolutePath))
        }
        val target = File(dir, APK_PREFIX + safeVersionName(info.versionName) + APK_SUFFIX)
        val part = File(dir, target.name + PART_SUFFIX)
        if (target.exists()) target.delete()

        val chain = UpdateConfig.chainFor(preferred)
        if (chain.isEmpty()) throw UpdateException(str(R.string.vm_update_err_download_no_source))

        val expected = info.sha256.trim()
        if (expected.isEmpty()) {
            part.delete()
            throw UpdateException(str(R.string.vm_update_err_missing_sha256))
        }

        var resumedAny = false
        var freshRetry = false
        while (true) {
            val failures = ArrayList<String>()
            var done = false
            for (source in chain) {
                if (done) break
                // 每个源用自己的地址重拼：仓库 .apk / OSS .zip
                val url = UpdateConfig.apkUrlOf(source, info.versionName)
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

        // 安装前签名一致性自检：SHA-256 与安装包同源，只能防传输损坏；
        // 新包签名与已安装应用不一致（或读不到签名）时一律拒绝安装，不给系统安装器弹窗的机会。
        when (signatureVerdict(installedSignatureDigests(context), archiveSignatureDigests(context, part))) {
            SignatureVerdict.MATCH -> Unit
            SignatureVerdict.MISMATCH -> {
                part.delete()
                target.delete()
                throw UpdateException(str(R.string.vm_update_err_signature_diff))
            }
            SignatureVerdict.UNKNOWN -> {
                part.delete()
                target.delete()
                throw UpdateException(str(R.string.vm_update_err_signature_unreadable))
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

    // ---------- 安装前签名一致性自检 ----------

    /** 签名比对结论：一致 / 不一致（拒绝安装） / 读不到签名（保守起见同样拒绝） */
    internal enum class SignatureVerdict { MATCH, MISMATCH, UNKNOWN }

    /**
     * 纯函数：把「已安装应用」与「下载到的新包」的签名证书摘要（SHA-256 十六进制）比一遍。
     * 大小写、顺序、重复项都不影响结论；任一侧为空表示读不到签名，返回 [SignatureVerdict.UNKNOWN]。
     */
    internal fun signatureVerdict(installed: List<String>, candidate: List<String>): SignatureVerdict {
        if (installed.isEmpty() || candidate.isEmpty()) return SignatureVerdict.UNKNOWN
        val a = installed.map { it.lowercase() }.distinct().sorted()
        val b = candidate.map { it.lowercase() }.distinct().sorted()
        return if (a == b) SignatureVerdict.MATCH else SignatureVerdict.MISMATCH
    }

    /** 下载到的新包的签名证书摘要；读不到（包解析失败 / 无权限）返回空列表 */
    private fun archiveSignatureDigests(context: Context, apk: File): List<String> = try {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNATURES)
        }
        if (info == null) emptyList() else digestsOf(info)
    } catch (t: Throwable) {
        emptyList()
    }

    /** 当前已安装应用的签名证书摘要；读不到返回空列表 */
    private fun installedSignatureDigests(context: Context): List<String> = try {
        val pm = context.packageManager
        val pkg = context.packageName
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
        }
        digestsOf(info)
    } catch (t: Throwable) {
        emptyList()
    }

    private fun digestsOf(info: PackageInfo): List<String> {
        val signatures: Array<Signature>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo
            when {
                signingInfo == null -> null
                signingInfo.hasMultipleSigners() -> signingInfo.apkContentsSigners
                else -> signingInfo.signingCertificateHistory
            }
        } else {
            @Suppress("DEPRECATION")
            info.signatures
        }
        return signatures?.map { sha256Hex(it.toByteArray()) } ?: emptyList()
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

    /** 远端 versionName 会拼进文件名，先洗掉路径分隔符等危险字符 */
    private fun safeVersionName(raw: String): String {
        val cleaned = UNSAFE_NAME_CHARS.replace(raw.trim(), "_").trim('.')
        return if (cleaned.isEmpty()) "unknown" else cleaned.take(40)
    }

    private fun primitive(obj: JsonObject, name: String): JsonPrimitive? {
        val element = obj.get(name) ?: return null
        if (element.isJsonNull) return null
        if (!element.isJsonPrimitive) throw UpdateException(str(R.string.vm_update_err_field_type, name))
        return element.asJsonPrimitive
    }

    private fun requireString(obj: JsonObject, name: String): String {
        val prim = primitive(obj, name) ?: throw UpdateException(str(R.string.vm_update_err_field_missing, name))
        val value = prim.asString.trim()
        if (value.isEmpty()) throw UpdateException(str(R.string.vm_update_err_field_empty, name))
        return value
    }

    private fun optionalString(obj: JsonObject, name: String, defaultValue: String): String {
        val prim = primitive(obj, name) ?: return defaultValue
        return prim.asString
    }

    private fun requireInt(obj: JsonObject, name: String): Int {
        val prim = primitive(obj, name) ?: throw UpdateException(str(R.string.vm_update_err_field_missing, name))
        val text = prim.asString.trim()
        return text.toIntOrNull()
            ?: text.toDoubleOrNull()?.let { d ->
                if (d % 1.0 == 0.0 && d >= Int.MIN_VALUE.toDouble() && d <= Int.MAX_VALUE.toDouble()) {
                    d.toInt()
                } else {
                    null
                }
            }
            ?: throw UpdateException(str(R.string.vm_update_err_field_invalid, name, text))
    }

    private fun optionalLong(obj: JsonObject, name: String, defaultValue: Long): Long {
        val prim = primitive(obj, name) ?: return defaultValue
        val text = prim.asString.trim()
        return text.toLongOrNull()
            ?: text.toDoubleOrNull()?.let { d ->
                if (d % 1.0 == 0.0 && d >= Long.MIN_VALUE.toDouble() && d <= Long.MAX_VALUE.toDouble()) {
                    d.toLong()
                } else {
                    null
                }
            }
            ?: throw UpdateException(str(R.string.vm_update_err_field_invalid, name, text))
    }

    private fun optionalBoolean(obj: JsonObject, name: String, defaultValue: Boolean): Boolean {
        val prim = primitive(obj, name) ?: return defaultValue
        if (prim.isBoolean) return prim.asBoolean
        if (prim.isString) {
            return when (prim.asString.trim().lowercase()) {
                "true" -> true
                "false" -> false
                else -> throw UpdateException(str(R.string.vm_update_err_field_invalid, name, prim.asString))
            }
        }
        throw UpdateException(str(R.string.vm_update_err_field_invalid, name, prim.asString))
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
