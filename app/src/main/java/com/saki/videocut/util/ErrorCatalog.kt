package com.saki.videocut.util

import android.content.Context
import androidx.annotation.StringRes
import com.saki.videocut.ErrorInfo
import com.saki.videocut.R
import com.saki.videocut.extract.ExtractException
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.CancellationException

/**
 * 错误种类：每种对应「人话结论 / 可能原因 / 建议步骤」三段文案（strings_errors.xml）。
 * 新增种类时三份语言文件都要补 <base>_title / <base>_reason / <base>_steps。
 */
enum class ErrorKind(
    @StringRes val titleRes: Int,
    @StringRes val reasonRes: Int,
    @StringRes val stepsRes: Int
) {
    OFFLINE(R.string.err_offline_title, R.string.err_offline_reason, R.string.err_offline_steps),
    DNS(R.string.err_dns_title, R.string.err_dns_reason, R.string.err_dns_steps),
    TIMEOUT(R.string.err_timeout_title, R.string.err_timeout_reason, R.string.err_timeout_steps),
    CONN_REFUSED(R.string.err_conn_refused_title, R.string.err_conn_refused_reason, R.string.err_conn_refused_steps),
    HTTP_403(R.string.err_http_403_title, R.string.err_http_403_reason, R.string.err_http_403_steps),
    HTTP_404(R.string.err_http_404_title, R.string.err_http_404_reason, R.string.err_http_404_steps),
    HTTP_429(R.string.err_http_429_title, R.string.err_http_429_reason, R.string.err_http_429_steps),
    HTTP_5XX(R.string.err_http_5xx_title, R.string.err_http_5xx_reason, R.string.err_http_5xx_steps),
    BILI_412(R.string.err_bili_412_title, R.string.err_bili_412_reason, R.string.err_bili_412_steps),
    BILI_352(R.string.err_bili_352_title, R.string.err_bili_352_reason, R.string.err_bili_352_steps),
    BILI_509(R.string.err_bili_509_title, R.string.err_bili_509_reason, R.string.err_bili_509_steps),
    BILI_799(R.string.err_bili_799_title, R.string.err_bili_799_reason, R.string.err_bili_799_steps),
    SESSDATA_MISSING(R.string.err_sessdata_missing_title, R.string.err_sessdata_missing_reason, R.string.err_sessdata_missing_steps),
    SESSDATA_EXPIRED(R.string.err_sessdata_expired_title, R.string.err_sessdata_expired_reason, R.string.err_sessdata_expired_steps),
    NOT_LOGGED_IN(R.string.err_not_logged_in_title, R.string.err_not_logged_in_reason, R.string.err_not_logged_in_steps),
    DISK_FULL(R.string.err_disk_full_title, R.string.err_disk_full_reason, R.string.err_disk_full_steps),
    STORAGE_PERMISSION(R.string.err_storage_permission_title, R.string.err_storage_permission_reason, R.string.err_storage_permission_steps),
    FILE_NOT_FOUND(R.string.err_file_not_found_title, R.string.err_file_not_found_reason, R.string.err_file_not_found_steps),
    FILE_CORRUPT(R.string.err_file_corrupt_title, R.string.err_file_corrupt_reason, R.string.err_file_corrupt_steps),
    MODEL_MISSING(R.string.err_model_missing_title, R.string.err_model_missing_reason, R.string.err_model_missing_steps),
    MODEL_DOWNLOAD(R.string.err_model_download_title, R.string.err_model_download_reason, R.string.err_model_download_steps),
    MODEL_CHECKSUM(R.string.err_model_checksum_title, R.string.err_model_checksum_reason, R.string.err_model_checksum_steps),
    DECODE(R.string.err_decode_title, R.string.err_decode_reason, R.string.err_decode_steps),
    ENCODER(R.string.err_encoder_title, R.string.err_encoder_reason, R.string.err_encoder_steps),
    OOM(R.string.err_oom_title, R.string.err_oom_reason, R.string.err_oom_steps),
    CANCELLED(R.string.err_cancelled_title, R.string.err_cancelled_reason, R.string.err_cancelled_steps),
    LINK_UNRECOGNIZED(R.string.err_link_unknown_title, R.string.err_link_unknown_reason, R.string.err_link_unknown_steps),
    UNSUPPORTED_PLATFORM(R.string.err_platform_unsupported_title, R.string.err_platform_unsupported_reason, R.string.err_platform_unsupported_steps),
    PARSE_FAILED(R.string.err_parse_title, R.string.err_parse_reason, R.string.err_parse_steps),
    BAD_RESPONSE(R.string.err_bad_response_title, R.string.err_bad_response_reason, R.string.err_bad_response_steps),
    IO_ERROR(R.string.err_io_title, R.string.err_io_reason, R.string.err_io_steps),
    TASK_ACTIVE(R.string.err_task_active_title, R.string.err_task_active_reason, R.string.err_task_active_steps),
    NO_VIDEO_INFO(R.string.err_no_video_info_title, R.string.err_no_video_info_reason, R.string.err_no_video_info_steps),
    OUTPUT_OVERWRITE(R.string.err_output_overwrite_title, R.string.err_output_overwrite_reason, R.string.err_output_overwrite_steps),
    FOREGROUND_SERVICE(R.string.err_foreground_service_title, R.string.err_foreground_service_reason, R.string.err_foreground_service_steps),
    BENCHMARK_FAILED(R.string.err_benchmark_title, R.string.err_benchmark_reason, R.string.err_benchmark_steps),
    PLAYBACK(R.string.err_playback_title, R.string.err_playback_reason, R.string.err_playback_steps),
    NO_PLAYABLE_URL(R.string.err_no_playable_url_title, R.string.err_no_playable_url_reason, R.string.err_no_playable_url_steps),
    UPDATE(R.string.err_update_title, R.string.err_update_reason, R.string.err_update_steps),
    UNKNOWN(R.string.err_unknown_title, R.string.err_unknown_reason, R.string.err_unknown_steps)
}

/** 归一化后的错误：种类 + 错误码 + 原始信息（用于技术细节）。 */
data class ErrorSpec(
    val kind: ErrorKind,
    val code: Int = 0,
    val rawMessage: String = "",
    val exceptionName: String = "",
    val stack: String = ""
)

/**
 * 报错文案体系入口：把异常 / 错误码归一化成 [ErrorSpec]，再按当前语言解析成 [ErrorInfo]。
 * 用户可见文字全部来自 strings_errors.xml；这里只做分类，不写死中文。
 */
object ErrorCatalog {

    const val SOURCE_PARSE = "parse"
    const val SOURCE_ENHANCE = "enhance"
    const val SOURCE_PLAYER = "player"
    const val SOURCE_UPDATE = "update"
    const val SOURCE_MODEL = "model"

    /** 技术细节里最多保留的堆栈行数。 */
    const val MAX_STACK_LINES = 12

    private const val MAX_RAW_CHARS = 400
    private const val MAX_CAUSE_DEPTH = 8

    private val HTTP_CODE_REGEX = Regex("(?i)(?:http|https|status|code|状态|返回)[^0-9]{0,12}(\\d{3})")

    @StringRes
    fun sourceLabelRes(source: String): Int = when (source) {
        SOURCE_PARSE -> R.string.error_stage_parse
        SOURCE_ENHANCE -> R.string.error_stage_enhance
        SOURCE_PLAYER -> R.string.error_stage_playback
        SOURCE_UPDATE -> R.string.error_stage_update
        SOURCE_MODEL -> R.string.error_stage_model
        else -> 0
    }

    fun stageLabel(context: Context, @StringRes stageRes: Int): String =
        if (stageRes == 0) "" else context.getString(stageRes)

    fun sourceLabel(context: Context, source: String): String {
        val res = sourceLabelRes(source)
        return if (res == 0) "" else context.getString(res)
    }

    fun of(kind: ErrorKind, code: Int = 0, raw: String = ""): ErrorSpec = ErrorSpec(kind, code, raw)

    /** 走 cause 链分类；[ErrorSpec.rawMessage] / exceptionName / stack 保留原始信息。 */
    fun classify(e: Throwable): ErrorSpec {
        val chain = generateSequence(e) { it.cause }.take(MAX_CAUSE_DEPTH).toList()
        val raw = chain.mapNotNull { it.message?.takeIf { m -> m.isNotBlank() } }
            .joinToString(" | ")
            .take(MAX_RAW_CHARS)
        val names = chain.joinToString(" <- ") { it.javaClass.name }
        val code = chain.filterIsInstance<ExtractException>().firstOrNull()?.code ?: 0
        return ErrorSpec(
            kind = kindOf(chain),
            code = code,
            rawMessage = raw,
            exceptionName = names,
            stack = stackOf(e)
        )
    }

    fun classifyCode(code: Int, message: String = ""): ErrorSpec {
        val kind = when (code) {
            -412 -> ErrorKind.BILI_412
            -352 -> ErrorKind.BILI_352
            -509 -> ErrorKind.BILI_509
            -799 -> ErrorKind.BILI_799
            403 -> ErrorKind.HTTP_403
            404 -> ErrorKind.HTTP_404
            429 -> ErrorKind.HTTP_429
            in 500..599 -> ErrorKind.HTTP_5XX
            else -> classifyMessage(message) ?: if (code != 0) ErrorKind.PARSE_FAILED else ErrorKind.UNKNOWN
        }
        return ErrorSpec(kind, code, message)
    }

    /**
     * 纯文本分类。extract 模块抛出的原始消息是中文子串，这里匹配的是「已有代码里的字面量」，
     * 不是用户可见文案；用户看到的结论 / 原因 / 建议仍然来自字符串资源。
     */
    fun classifyMessage(text: String): ErrorKind? {
        if (text.isBlank()) return null
        val lower = text.lowercase()

        // 状态码无法判定时继续往下走文本规则（例如「返回了异常状态（40005）」仍按解析失败处理）
        when (val status = httpStatusOf(text)) {
            401 -> return ErrorKind.NOT_LOGGED_IN
            403 -> return ErrorKind.HTTP_403
            404 -> return ErrorKind.HTTP_404
            429 -> return ErrorKind.HTTP_429
            in 500..599 -> return ErrorKind.HTTP_5XX
            else -> if (status == null) Unit
        }

        if (lower.contains("sessdata")) {
            return when {
                containsAny(lower, "失效", "过期", "invalid", "expired", "unauthorized") -> ErrorKind.SESSDATA_EXPIRED
                else -> ErrorKind.SESSDATA_MISSING
            }
        }
        return when {
            containsAny(lower, "未登录", "需要登录", "请先登录", "not logged", "login required") -> ErrorKind.NOT_LOGGED_IN
            containsAny(lower, "没认出来", "不属于已知平台", "没有「", "unrecognized link") -> ErrorKind.LINK_UNRECOGNIZED
            containsAny(lower, "暂不支持", "不支持该平台", "unsupported platform") -> ErrorKind.UNSUPPORTED_PLATFORM
            containsAny(lower, "暂无法解析", "无法解析", "解析失败", "cannot parse") -> ErrorKind.PARSE_FAILED
            containsAny(lower, "空间不足", "磁盘已满", "磁盘空间", "no space left", "enospc") -> ErrorKind.DISK_FULL
            containsAny(lower, "权限", "permission denied", "eacces", "operation not permitted") -> ErrorKind.STORAGE_PERMISSION
            containsAny(lower, "文件不存在", "找不到文件", "no such file", "file not found") -> ErrorKind.FILE_NOT_FOUND
            containsAny(lower, "文件损坏", "已损坏", "corrupt", "truncated file") -> ErrorKind.FILE_CORRUPT
            containsAny(lower, "校验", "checksum", "sha256", "hash mismatch") -> ErrorKind.MODEL_CHECKSUM
            containsAny(lower, "模型未安装", "模型不存在", "尚未安装模型", "model not installed") -> ErrorKind.MODEL_MISSING
            containsAny(lower, "模型下载", "下载模型", "model download") -> ErrorKind.MODEL_DOWNLOAD
            containsAny(lower, "编码器", "encoder") -> ErrorKind.ENCODER
            containsAny(lower, "解码", "decode", "mediacodec") -> ErrorKind.DECODE
            containsAny(lower, "outofmemory", "out of memory", "内存不足") -> ErrorKind.OOM
            containsAny(lower, "没有可播放", "no playable") -> ErrorKind.NO_PLAYABLE_URL
            containsAny(lower, "json", "格式不正确", "malformed", "unexpected token") -> ErrorKind.BAD_RESPONSE
            containsAny(lower, "unable to resolve host", "enetunreach", "network is unreachable", "网络不可用") -> ErrorKind.OFFLINE
            containsAny(lower, "connection refused", "econnrefused") -> ErrorKind.CONN_REFUSED
            containsAny(lower, "timed out", "timeout") -> ErrorKind.TIMEOUT
            else -> null
        }
    }

    private fun kindOf(chain: List<Throwable>): ErrorKind {
        if (chain.any { it is CancellationException }) return ErrorKind.CANCELLED
        if (chain.any { it is OutOfMemoryError }) return ErrorKind.OOM
        chain.filterIsInstance<ExtractException>().firstOrNull()?.let { ex ->
            return classifyCode(ex.code, ex.message.orEmpty()).kind
        }
        for (t in chain) {
            kindOfThrowable(t)?.let { return it }
        }
        for (t in chain) {
            classifyMessage(t.message.orEmpty())?.let { return it }
        }
        return if (chain.any { it is IOException }) ErrorKind.IO_ERROR else ErrorKind.UNKNOWN
    }

    private fun kindOfThrowable(t: Throwable): ErrorKind? {
        val lower = (t.message ?: "").lowercase()
        return when {
            t is UnknownHostException -> ErrorKind.DNS
            t is SocketTimeoutException -> ErrorKind.TIMEOUT
            t is ConnectException -> ErrorKind.CONN_REFUSED
            t is NoRouteToHostException -> ErrorKind.CONN_REFUSED
            t is FileNotFoundException -> ErrorKind.FILE_NOT_FOUND
            t is SecurityException -> ErrorKind.STORAGE_PERMISSION
            t is java.io.EOFException -> ErrorKind.FILE_CORRUPT
            t is java.util.zip.ZipException -> ErrorKind.FILE_CORRUPT
            t is IllegalStateException && lower.contains("codec") -> ErrorKind.DECODE
            lower.contains("enospc") || lower.contains("no space left") -> ErrorKind.DISK_FULL
            lower.contains("eacces") -> ErrorKind.STORAGE_PERMISSION
            lower.contains("enetunreach") -> ErrorKind.OFFLINE
            lower.contains("econnrefused") -> ErrorKind.CONN_REFUSED
            else -> null
        }
    }

    private fun httpStatusOf(text: String): Int? {
        val m = HTTP_CODE_REGEX.find(text) ?: return null
        return m.groupValues[1].toIntOrNull()
    }

    private fun containsAny(text: String, vararg needles: String): Boolean =
        needles.any { text.contains(it) }

    private fun stackOf(e: Throwable): String {
        val head = e.javaClass.name + (e.message?.takeIf { it.isNotBlank() }?.let { ": " + it.take(200) } ?: "")
        val frames = e.stackTrace.take(MAX_STACK_LINES).joinToString("\n") { "    at " + it.toString() }
        val more = e.stackTrace.size - MAX_STACK_LINES
        val tail = if (more > 0) "\n    ... " + more + " more" else ""
        return listOf(head, frames + tail).filter { it.isNotBlank() }.joinToString("\n")
    }

    /** 技术细节文本（错误码 / 原始 message / 异常类型 / 堆栈前若干行）。 */
    fun buildDetail(context: Context, spec: ErrorSpec): String {
        val code = if (spec.code != 0) spec.code.toString() else context.getString(R.string.error_detail_code_none)
        val raw = spec.rawMessage.ifBlank { context.getString(R.string.error_detail_raw_none) }
        val name = spec.exceptionName.ifBlank { context.getString(R.string.error_detail_raw_none) }
        val stack = spec.stack.ifBlank { context.getString(R.string.error_detail_no_stack) }
        return context.getString(R.string.error_detail_format, code, raw, name, stack)
    }

    fun stepsOf(context: Context, kind: ErrorKind): List<String> =
        context.getString(kind.stepsRes)
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    /** 步骤带序号拼成一段文字（诊断信息与旧版 advice 字段用）。 */
    fun numbered(steps: List<String>): String =
        steps.mapIndexed { i, s -> (i + 1).toString() + ". " + s }.joinToString("\n")

    fun fromSpec(context: Context, spec: ErrorSpec, source: String = "", stage: String = ""): ErrorInfo {
        val steps = stepsOf(context, spec.kind)
        return ErrorInfo(
            title = context.getString(spec.kind.titleRes),
            reason = context.getString(spec.kind.reasonRes),
            detail = buildDetail(context, spec),
            advice = numbered(steps),
            kind = spec.kind,
            code = spec.code,
            source = source,
            stage = stage,
            steps = steps
        )
    }

    fun fromKind(
        context: Context,
        kind: ErrorKind,
        source: String = "",
        stage: String = "",
        raw: String = "",
        code: Int = 0
    ): ErrorInfo = fromSpec(context, ErrorSpec(kind, code, raw), source, stage)

    fun fromThrowable(
        context: Context,
        e: Throwable,
        source: String = SOURCE_PARSE,
        stage: String = ""
    ): ErrorInfo = fromSpec(context, classify(e), source, stage)
}
