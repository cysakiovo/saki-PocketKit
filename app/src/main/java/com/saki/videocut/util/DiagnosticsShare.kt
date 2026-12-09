package com.saki.videocut.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.saki.videocut.BuildConfig
import com.saki.videocut.ErrorInfo
import com.saki.videocut.UiState
import com.saki.videocut.enhance.EnhanceTuning
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.annotation.RequiresApi

/**
 * 诊断信息的「一键复制 / 一键下载」统一入口（报错弹窗、补帧错误卡片、播放错误、首页错误条共用）。
 *
 * 采集复用 [DiagnosticsCollector]（输出标签为中性英文，给开发者看）；
 * 保存优先写 MediaStore.Downloads（API 29+），失败退回应用外部目录 getExternalFilesDir("diagnostics")。
 */
object DiagnosticsShare {

    /** Downloads 下与外部目录里使用的子目录名。 */
    const val DIAG_DIR = "diagnostics"

    private const val CLIP_LABEL = "saki-PocketKit diagnostics"
    private const val MIME_TEXT = "text/plain"
    private const val FILE_PREFIX = "saki-pocketkit-diagnostics-"

    /** 保存结果：[displayPath] 是给用户看的路径；[uri] 仅在 MediaStore 成功时非空。 */
    data class SaveResult(
        val ok: Boolean,
        val fileName: String,
        val displayPath: String,
        val uri: Uri? = null
    )

    fun toRecord(source: String, info: ErrorInfo): ErrorRecord = ErrorRecord(
        source = source,
        title = info.title,
        reason = info.reason,
        detail = info.detail,
        advice = info.advice
    )

    /** 当前状态里所有待上报错误（解析 + 补帧 / 增强）。 */
    fun records(state: UiState): List<ErrorRecord> = listOfNotNull(
        state.error?.let { toRecord(ErrorCatalog.SOURCE_PARSE, it) },
        state.enhanceError?.let { toRecord(ErrorCatalog.SOURCE_ENHANCE, it) }
    )

    fun defaultFileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        return FILE_PREFIX + stamp + ".txt"
    }

    private fun input(errors: List<ErrorRecord>, userThreadChoice: Int): DiagnosticsInput = DiagnosticsInput(
        appVersion = BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")",
        generatedAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()),
        userThreadChoice = userThreadChoice,
        errors = errors
    )

    /** 采集诊断文本（IO 线程）。 */
    suspend fun collectDiagnostics(
        context: Context,
        errors: List<ErrorRecord>,
        userThreadChoice: Int = EnhanceTuning.THREADS_AUTO
    ): String = withContext(Dispatchers.IO) { collectDiagnosticsBlocking(context, errors, userThreadChoice) }

    /** 采集诊断文本（阻塞；调用方需自行保证不在主线程）。 */
    fun collectDiagnosticsBlocking(
        context: Context,
        errors: List<ErrorRecord>,
        userThreadChoice: Int = EnhanceTuning.THREADS_AUTO
    ): String = runCatching {
        androidDiagnosticsCollector(context.applicationContext).collect(input(errors, userThreadChoice))
    }.getOrElse { t ->
        // 采集自身失败也要能导出一点信息
        buildString {
            append(DiagnosticsCollector.HEADER).append('\n')
            append("collector failed: ").append(t.javaClass.name)
            val msg = t.message
            if (!msg.isNullOrBlank()) append(": ").append(msg)
            append('\n')
            errors.forEach { e ->
                append('\n').append('[').append(e.source).append("] ").append(e.title).append('\n')
                if (e.reason.isNotBlank()) append(e.reason).append('\n')
                if (e.detail.isNotBlank()) append(e.detail).append('\n')
            }
        }
    }

    /** 复制到剪贴板。 */
    fun copyToClipboard(context: Context, text: String): Boolean = runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(CLIP_LABEL, text))
        true
    }.getOrDefault(false)

    /** 保存为文本文件：优先 Downloads，其次应用外部目录。 */
    fun saveToFile(context: Context, text: String, fileName: String = defaultFileName()): SaveResult {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaMediaStore(context, text, fileName)?.let { return it }
        }
        return saveToExternalFiles(context, text, fileName)
    }

    // 仅在 SDK >= 29 时调用，调用方已做版本判断（lint NewApi）
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun saveViaMediaStore(context: Context, text: String, fileName: String): SaveResult? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, MIME_TEXT)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + DIAG_DIR)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = runCatching {
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        }.getOrNull() ?: return null
        return try {
            val out = resolver.openOutputStream(uri) ?: throw IOException("openOutputStream returned null")
            out.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            SaveResult(true, fileName, Environment.DIRECTORY_DOWNLOADS + "/" + DIAG_DIR + "/" + fileName, uri)
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    private fun saveToExternalFiles(context: Context, text: String, fileName: String): SaveResult {
        val dir = context.getExternalFilesDir(DIAG_DIR) ?: File(context.filesDir, DIAG_DIR)
        return try {
            if (!dir.exists() && !dir.mkdirs()) throw IOException("mkdirs failed: " + dir.absolutePath)
            val file = File(dir, fileName)
            file.writeText(text, Charsets.UTF_8)
            SaveResult(true, fileName, file.absolutePath, null)
        } catch (t: Throwable) {
            SaveResult(false, fileName, "", null)
        }
    }

    /**
     * 分享诊断文本：先尝试 FileProvider 分享文件（需要 res/xml/file_paths.xml 声明 diagnostics 路径），
     * 不可用时退回纯文本分享。
     */
    fun shareText(context: Context, text: String, fileName: String = defaultFileName()): Boolean {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = MIME_TEXT
            putExtra(Intent.EXTRA_SUBJECT, fileName)
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val uri = runCatching {
            val dir = context.getExternalFilesDir(DIAG_DIR) ?: File(context.cacheDir, DIAG_DIR)
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, fileName)
            file.writeText(text, Charsets.UTF_8)
            FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        }.getOrNull()
        if (uri != null) {
            send.putExtra(Intent.EXTRA_STREAM, uri)
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return runCatching {
            val chooser = Intent.createChooser(send, null)
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
    }
}
