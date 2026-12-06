package com.saki.videocut.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.google.gson.JsonObject
import com.saki.videocut.BuildConfig
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import kotlinx.coroutines.CancellationException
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
 * 应用内更新：拉版本信息 -> 下载 APK -> 校验 SHA-256 -> 生成安装 Intent。
 * 只做数据与文件层，不做任何 UI、不弹 Toast、不读 BuildConfig 以外的项目配置。
 */
object UpdateManager {

    private const val UPDATE_DIR = "update"
    private const val APK_PREFIX = "saki-VideoCut-"
    private const val APK_SUFFIX = ".apk"
    private const val PART_SUFFIX = ".part"
    private const val APK_MIME = "application/vnd.android.package-archive"
    private const val BUFFER_SIZE = 64 * 1024

    private val HEX_CHARS = "0123456789abcdef".toCharArray()
    private val UNSAFE_NAME_CHARS = Regex("[^A-Za-z0-9._-]")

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

    // ---------- 版本信息 ----------

    /** GET [UpdateConfig.versionUrl] 并解析；HTTP 非 2xx / JSON 缺字段 / 字段非法都抛 [UpdateException] */
    suspend fun fetchVersion(): UpdateInfo = withContext(Dispatchers.IO) {
        val scope = this
        if (!UpdateConfig.isConfigured) throw UpdateException("更新服务未配置")
        val request = Request.Builder().url(UpdateConfig.versionUrl).get().build()
        val json = try {
            executeCancellable(request) { response ->
                if (!response.isSuccessful) {
                    throw UpdateException("检查更新失败：HTTP " + response.code, response.code)
                }
                response.body?.string() ?: throw UpdateException("检查更新失败：响应为空")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UpdateException) {
            throw e
        } catch (e: IOException) {
            scope.ensureActive()
            throw UpdateException("检查更新失败：" + (e.message ?: e.javaClass.simpleName))
        } catch (e: IllegalArgumentException) {
            throw UpdateException("更新地址非法：" + (e.message ?: e.javaClass.simpleName))
        }
        parseVersionJson(json)
    }

    /** 解析 version.json；缺字段、类型不对、versionCode <= 0、apkUrl 不以 http 开头都抛 [UpdateException] */
    internal fun parseVersionJson(json: String): UpdateInfo {
        if (json.isBlank()) throw UpdateException("版本信息为空")
        val root = try {
            JsonParser.parseString(json)
        } catch (e: Exception) {
            throw UpdateException("版本信息解析失败：" + (e.message ?: e.javaClass.simpleName))
        }
        if (root == null || !root.isJsonObject) {
            throw UpdateException("版本信息格式错误：根节点不是 JSON 对象")
        }
        val obj = root.asJsonObject

        val versionCode = requireInt(obj, "versionCode")
        if (versionCode <= 0) throw UpdateException("版本信息非法：versionCode=" + versionCode)

        val versionName = requireString(obj, "versionName")
        val apkUrl = requireString(obj, "apkUrl")
        if (!apkUrl.startsWith("http", ignoreCase = true)) {
            throw UpdateException("版本信息非法：apkUrl 必须以 http 开头")
        }
        val sha256 = requireString(obj, "sha256")
        val size = optionalLong(obj, "size", 0L)
        if (size < 0L) throw UpdateException("版本信息非法：size=" + size)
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

    /**
     * 下载 [UpdateInfo.apkUrl] 到 cacheDir/update/saki-VideoCut-<versionName>.apk（先写 .part 再改名）。
     * 每 64KB 回调一次 (已下载, 总长)；总长优先用 [UpdateInfo.size]，响应带 Content-Length 就用它。
     * 下载完校验 SHA-256，不一致删文件并抛 [UpdateException]；协程取消时删除 .part。
     */
    suspend fun download(
        context: Context,
        info: UpdateInfo,
        onProgress: (Long, Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val scope = this
        val dir = File(context.cacheDir, UPDATE_DIR)
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw UpdateException("无法创建更新目录：" + dir.absolutePath)
        }
        val target = File(dir, APK_PREFIX + safeVersionName(info.versionName) + APK_SUFFIX)
        val part = File(dir, target.name + PART_SUFFIX)
        if (target.exists()) target.delete()
        if (part.exists()) part.delete()

        val request = Request.Builder().url(info.apkUrl).get().build()
        var downloaded = 0L
        var total = info.size
        try {
            executeCancellable(request) { response ->
                if (!response.isSuccessful) {
                    throw UpdateException("下载失败：HTTP " + response.code, response.code)
                }
                val body = response.body ?: throw UpdateException("下载失败：响应为空")
                val contentLength = body.contentLength()
                if (contentLength > 0L) total = contentLength
                body.byteStream().use { input ->
                    FileOutputStream(part).use { output ->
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
            }
            onProgress(downloaded, if (total > 0L) total else downloaded)
            if (downloaded <= 0L) throw UpdateException("下载失败：文件为空")
        } catch (e: CancellationException) {
            part.delete()
            throw e
        } catch (e: UpdateException) {
            part.delete()
            throw e
        } catch (e: IOException) {
            part.delete()
            scope.ensureActive()
            throw UpdateException("下载失败：" + (e.message ?: e.javaClass.simpleName))
        }

        val expected = info.sha256.trim()
        if (expected.isEmpty()) {
            part.delete()
            throw UpdateException("校验失败：版本信息缺少 sha256")
        }
        val actual = sha256OfFile(part)
        if (!actual.equals(expected, ignoreCase = true)) {
            part.delete()
            target.delete()
            throw UpdateException("校验失败：期望 " + expected + "，实际 " + actual)
        }
        if (target.exists() && !target.delete()) {
            part.delete()
            throw UpdateException("无法替换旧更新包：" + target.absolutePath)
        }
        if (!part.renameTo(target)) {
            part.delete()
            throw UpdateException("无法保存更新包：" + target.absolutePath)
        }
        target
    }

    /** 删除 cacheDir/update 下所有 .apk / .part（启动时调用） */
    fun cleanupOldApks(context: Context) {
        val dir = File(context.cacheDir, UPDATE_DIR)
        if (!dir.isDirectory) return
        val files = dir.listFiles() ?: return
        for (file in files) {
            if (!file.isFile) continue
            val name = file.name
            if (name.endsWith(APK_SUFFIX, ignoreCase = true) ||
                name.endsWith(PART_SUFFIX, ignoreCase = true)
            ) {
                file.delete()
            }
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
        if (!element.isJsonPrimitive) throw UpdateException("版本信息字段类型错误：" + name)
        return element.asJsonPrimitive
    }

    private fun requireString(obj: JsonObject, name: String): String {
        val prim = primitive(obj, name) ?: throw UpdateException("版本信息缺字段：" + name)
        val value = prim.asString.trim()
        if (value.isEmpty()) throw UpdateException("版本信息字段为空：" + name)
        return value
    }

    private fun optionalString(obj: JsonObject, name: String, defaultValue: String): String {
        val prim = primitive(obj, name) ?: return defaultValue
        return prim.asString
    }

    private fun requireInt(obj: JsonObject, name: String): Int {
        val prim = primitive(obj, name) ?: throw UpdateException("版本信息缺字段：" + name)
        val text = prim.asString.trim()
        return text.toIntOrNull()
            ?: text.toDoubleOrNull()?.let { d ->
                if (d % 1.0 == 0.0 && d >= Int.MIN_VALUE.toDouble() && d <= Int.MAX_VALUE.toDouble()) {
                    d.toInt()
                } else {
                    null
                }
            }
            ?: throw UpdateException("版本信息非法：" + name + "=" + text)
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
            ?: throw UpdateException("版本信息非法：" + name + "=" + text)
    }

    private fun optionalBoolean(obj: JsonObject, name: String, defaultValue: Boolean): Boolean {
        val prim = primitive(obj, name) ?: return defaultValue
        if (prim.isBoolean) return prim.asBoolean
        if (prim.isString) {
            return when (prim.asString.trim().lowercase()) {
                "true" -> true
                "false" -> false
                else -> throw UpdateException("版本信息非法：" + name + "=" + prim.asString)
            }
        }
        throw UpdateException("版本信息非法：" + name + "=" + prim.asString)
    }
}

private const val COOLDOWN_PREFS = "saki_update"
private const val KEY_CHECKED_VERSION = "checked_version_code"
private const val KEY_CHECKED_AT = "checked_at"

/**
 * 检查更新的冷却判定（纯逻辑，不碰 Context，方便单测）。
 * 按「设备 + 相同版本」计 12 小时；升级到新版本后自动重置。
 */
object UpdateCooldown {

    const val COOLDOWN_MS: Long = 12L * 60 * 60 * 1000

    /**
     * 剩余冷却毫秒；0 表示可以检查。
     * storedVersion != currentVersion 视为未冷却（更新到新版本后自动重置）。
     * 未记录（storedAt <= 0）与时钟回拨（now < storedAt）都按未冷却处理。
     */
    fun remainingMs(storedVersion: Int, storedAt: Long, currentVersion: Int, now: Long): Long {
        if (storedVersion != currentVersion) return 0L
        if (storedAt <= 0L) return 0L
        val elapsed = now - storedAt
        if (elapsed < 0L) return 0L
        val remaining = COOLDOWN_MS - elapsed
        return if (remaining > 0L) remaining else 0L
    }
}

private fun cooldownPrefs(context: Context) =
    context.getSharedPreferences(COOLDOWN_PREFS, Context.MODE_PRIVATE)

/** 距离上次成功检查还剩多少毫秒；0 表示可以检查 */
fun cooldownRemainingMs(context: Context, now: Long = System.currentTimeMillis()): Long {
    val sp = cooldownPrefs(context)
    val storedVersion = sp.getInt(KEY_CHECKED_VERSION, 0)
    val storedAt = sp.getLong(KEY_CHECKED_AT, 0L)
    return UpdateCooldown.remainingMs(storedVersion, storedAt, BuildConfig.VERSION_CODE, now)
}

/** 记录一次成功检查：当前版本号 + 时间戳；用 commit() 立即落盘 */
fun markChecked(context: Context, now: Long = System.currentTimeMillis()) {
    cooldownPrefs(context)
        .edit()
        .putInt(KEY_CHECKED_VERSION, BuildConfig.VERSION_CODE)
        .putLong(KEY_CHECKED_AT, now)
        .commit()
}
