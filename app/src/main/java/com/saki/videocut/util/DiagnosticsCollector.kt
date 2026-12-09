package com.saki.videocut.util

import android.content.Context
import android.os.Build
import android.os.Process
import com.saki.videocut.enhance.EnhanceNative
import com.saki.videocut.enhance.EnhanceTuning
import com.saki.videocut.enhance.ModelInstaller
import java.io.File
import java.io.IOException

/** 机型 / 系统版本 / ABI 的读取口：线上读 [Build]，单测喂假数据。 */
interface DeviceInfoSource {
    fun manufacturer(): String
    fun model(): String
    fun androidRelease(): String
    fun sdkInt(): Int
    fun abis(): List<String>
}

/** 原生库运行时状态（线程与最近一次错误）的读取口。 */
interface EnhanceRuntimeSource {
    /** 检测到的逻辑核数；so 未加载或查询失败返回 0 */
    fun detectedCores(): Int

    /** 当前真正生效的 CPU 推理线程数（自动规划后的实际值）；so 未加载或查询失败返回 0 */
    fun effectiveThreads(): Int

    /** 原生库最近一次失败原因（会追加到「最近一次错误」段末尾）；没有则 null */
    fun lastError(): String?
}

/** 一个模型文件：相对模型根目录的路径 + 字节数（文件不存在时 [sizeBytes] < 0）。 */
data class ModelFile(val path: String, val sizeBytes: Long)

/** 模型版本信息的读取口。 */
interface ModelInfoSource {
    /** 模型版本常量（[ModelInstaller.MODEL_VERSION]） */
    fun modelVersion(): Int

    /** 模型根目录是否已装好（标记文件 + 各模型文件非空） */
    fun installed(): Boolean

    /** 安装标记里写的版本串（模型版本 + 各文件字节数，可当指纹用）；读不到时 null */
    fun installedStamp(): String?

    /** 各模型文件；一个都没有时返回空列表 */
    fun files(): List<ModelFile>
}

/** 本进程 logcat 的读取口。 */
interface LogcatSource {
    /**
     * 读本进程最近的日志行（实现侧已用 `-t maxLines` 限量，采集器还会再兜一层截断）。
     * 读取失败 / 超时抛异常即可，采集器统一写成「logcat 读取失败：<原因>」，不让异常逃到 UI。
     */
    fun readRecentLines(maxLines: Int): List<String>
}

/** 一条最近错误：出处 + 标题 + 原因 / 详情 / 建议（空串表示没有该字段）。 */
data class ErrorRecord(
    val source: String,
    val title: String,
    val reason: String = "",
    val detail: String = "",
    val advice: String = ""
)

/** 与平台无关的采集入参。 */
data class DiagnosticsInput(
    /** 应用版本（版本名 + 版本号），只做抬头用 */
    val appVersion: String = "",
    /** 采集时间（本地时间文本），只做抬头用 */
    val generatedAt: String = "",
    /** 补帧 / 增强的线程选择；[EnhanceTuning.THREADS_AUTO]（0）= 自动 */
    val userThreadChoice: Int = EnhanceTuning.THREADS_AUTO,
    /** 最近一次错误，按重要性从高到低排好 */
    val errors: List<ErrorRecord> = emptyList()
)

/**
 * 诊断信息采集：把机型 / ABI / 线程规划 / 模型版本 / 最近错误 / 本进程 logcat 拼成一段纯文本，
 * 供「复制诊断信息」按钮写进剪贴板。
 *
 * 平台相关读取（[Build]、logcat 子进程、模型文件、原生库状态）全部走接口注入：
 * 线上用文件末尾的 Android 实现，JVM 单测喂假实现，所以本类自身不碰任何 Android 类。
 * 采集是阻塞的（要起 logcat 子进程、读文件），必须在 Dispatchers.IO 上调用。
 */
class DiagnosticsCollector(
    private val device: DeviceInfoSource,
    private val runtime: EnhanceRuntimeSource,
    private val models: ModelInfoSource,
    private val logcat: LogcatSource
) {

    fun collect(input: DiagnosticsInput): String {
        val sb = StringBuilder()
        appendHeader(sb, input)
        appendDevice(sb)
        appendAbis(sb)
        appendThreads(sb, input)
        appendModels(sb)
        appendErrors(sb, input)
        appendLogcat(sb)
        return sb.toString()
    }

    private fun appendHeader(sb: StringBuilder, input: DiagnosticsInput) {
        sb.append(HEADER).append('\n')
        if (input.appVersion.isNotBlank()) sb.append("App version: ").append(input.appVersion).append('\n')
        if (input.generatedAt.isNotBlank()) sb.append("Generated at: ").append(input.generatedAt).append('\n')
        sb.append('\n')
    }

    private fun appendDevice(sb: StringBuilder) {
        sb.append(SECTION_DEVICE).append('\n')
        val vendor = safeText("unknown") { device.manufacturer() }.ifBlank { "unknown" }
        val model = safeText("unknown") { device.model() }.ifBlank { "unknown" }
        val release = safeText("unknown") { device.androidRelease() }.ifBlank { "unknown" }
        val sdk = safeInt(-1) { device.sdkInt() }
        sb.append(vendor).append(' ').append(model).append('\n')
        sb.append("Android ").append(release).append(" (SDK ")
            .append(if (sdk >= 0) sdk.toString() else "unknown").append(")").append('\n')
        sb.append('\n')
    }

    private fun appendAbis(sb: StringBuilder) {
        sb.append(SECTION_ABIS).append('\n')
        val abis = try {
            device.abis()
        } catch (t: Throwable) {
            emptyList()
        }
        val text = abis.filter { it.isNotBlank() }.joinToString(", ")
        sb.append(if (text.isEmpty()) "unknown" else text).append('\n')
        sb.append('\n')
    }

    private fun appendThreads(sb: StringBuilder, input: DiagnosticsInput) {
        sb.append(SECTION_THREADS).append('\n')
        val effective = safeInt(0) { runtime.effectiveThreads() }
        sb.append("Enhance threads: ")
        if (effective > 0) {
            sb.append(effective).append(" (native effective value, shared by interpolation and upscaling)")
        } else {
            sb.append("unknown (native library not loaded or query failed)")
        }
        sb.append('\n')
        sb.append("User choice: ")
        if (input.userThreadChoice <= EnhanceTuning.THREADS_AUTO) {
            sb.append("auto (planned from big cores, clamped to ")
                .append(EnhanceTuning.MIN_THREADS).append("–").append(EnhanceTuning.MAX_THREADS)
                .append(")")
        } else {
            sb.append("manual ").append(input.userThreadChoice)
        }
        sb.append('\n')
        val cores = safeInt(0) { runtime.detectedCores() }
        sb.append("Detected logical cores: ").append(if (cores > 0) cores.toString() else "unknown").append('\n')
        sb.append('\n')
    }

    private fun appendModels(sb: StringBuilder) {
        sb.append(SECTION_MODELS).append('\n')
        val version = safeInt(-1) { models.modelVersion() }
        sb.append("Model version: ").append(if (version >= 0) version.toString() else "unknown").append('\n')
        val installed = try {
            models.installed()
        } catch (t: Throwable) {
            false
        }
        sb.append("Install state: ").append(if (installed) "installed" else "not installed").append('\n')
        val stamp = try {
            models.installedStamp()
        } catch (t: Throwable) {
            null
        }
        sb.append("Install stamp: ").append(stamp?.takeIf { it.isNotBlank() } ?: "none").append('\n')
        val files = try {
            models.files()
        } catch (t: Throwable) {
            emptyList()
        }
        if (files.isEmpty()) {
            sb.append("Model files: none (not installed yet)").append('\n')
        } else {
            for (f in files) {
                sb.append(f.path).append(": ")
                if (f.sizeBytes >= 0) sb.append(f.sizeBytes).append(" bytes") else sb.append("missing")
                sb.append('\n')
            }
        }
        sb.append('\n')
    }

    private fun appendErrors(sb: StringBuilder, input: DiagnosticsInput) {
        sb.append(SECTION_ERRORS).append('\n')
        val records = ArrayList<ErrorRecord>(input.errors)
        val nativeError = try {
            runtime.lastError()
        } catch (t: Throwable) {
            null
        }
        if (!nativeError.isNullOrBlank()) {
            records.add(ErrorRecord(source = "native", title = nativeError))
        }
        if (records.isEmpty()) {
            sb.append("none").append('\n')
        } else {
            for (e in records) {
                sb.append('[').append(e.source).append("] ").append(e.title).append('\n')
                if (e.reason.isNotBlank()) sb.append("Reason: ").append(e.reason).append('\n')
                if (e.detail.isNotBlank()) sb.append("Detail: ").append(e.detail).append('\n')
                if (e.advice.isNotBlank()) sb.append("Advice: ").append(e.advice).append('\n')
            }
        }
        sb.append('\n')
    }

    private fun appendLogcat(sb: StringBuilder) {
        sb.append(SECTION_LOGCAT).append('\n')
        val lines = try {
            logcat.readRecentLines(MAX_LOGCAT_LINES)
        } catch (t: Throwable) {
            sb.append("logcat read failed: ").append(reasonOf(t)).append('\n')
            null
        }
        if (lines != null) {
            val recent = recentLines(lines)
            if (recent.isEmpty()) {
                sb.append("(no log lines)").append('\n')
            } else {
                for (line in recent) sb.append(line).append('\n')
            }
        }
    }

    private fun safeText(fallback: String, block: () -> String): String = try {
        block()
    } catch (t: Throwable) {
        fallback
    }

    private fun safeInt(fallback: Int, block: () -> Int): Int = try {
        block()
    } catch (t: Throwable) {
        fallback
    }

    private fun reasonOf(t: Throwable): String =
        t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName

    private fun recentLines(raw: List<String>): List<String> =
        raw.map { it.trimEnd('\r') }
            .dropLastWhile { it.isBlank() }
            .takeLast(MAX_LOGCAT_LINES)

    companion object {
        /** logcat 段最多保留的最近行数 */
        const val MAX_LOGCAT_LINES = 200

        const val HEADER = "saki-PocketKit diagnostics"
        const val SECTION_DEVICE = "[Device]"
        const val SECTION_ABIS = "[ABI]"
        const val SECTION_THREADS = "[Thread plan]"
        const val SECTION_MODELS = "[Model version]"
        const val SECTION_ERRORS = "[Latest error]"
        const val SECTION_LOGCAT = "[logcat (last 200 lines)]"
    }
}

/** 线上实现：机型 / 系统版本 / ABI 读 [Build]。 */
class AndroidDeviceInfoSource : DeviceInfoSource {
    override fun manufacturer(): String = Build.MANUFACTURER.orEmpty()
    override fun model(): String = Build.MODEL.orEmpty()
    override fun androidRelease(): String = Build.VERSION.RELEASE.orEmpty()
    override fun sdkInt(): Int = Build.VERSION.SDK_INT
    override fun abis(): List<String> = Build.SUPPORTED_ABIS.toList()
}

/** 线上实现：线程与最近错误直接问原生库（so 未加载时各接口都有安全兜底）。 */
class NativeEnhanceRuntimeSource : EnhanceRuntimeSource {
    override fun detectedCores(): Int = EnhanceNative.detectedCoresSafe()
    override fun effectiveThreads(): Int = EnhanceNative.effectiveThreadsSafe()
    override fun lastError(): String? = EnhanceNative.lastError()
}

/**
 * 线上实现：读应用私有目录下 [ModelInstaller] 装好的模型。
 * 只读文件元数据，不碰 assets、不触发重装。
 */
class InstalledModelInfoSource(context: Context) : ModelInfoSource {

    private val root = File(context.filesDir, MODEL_ROOT_DIR)

    override fun modelVersion(): Int = ModelInstaller.MODEL_VERSION

    override fun installed(): Boolean = ModelInstaller.isComplete(root)

    override fun installedStamp(): String? {
        val stamp = File(root, STAMP_NAME)
        if (!stamp.isFile) return null
        return stamp.readText().trim().takeIf { it.isNotEmpty() }
    }

    override fun files(): List<ModelFile> {
        val out = ArrayList<ModelFile>()
        for (sub in SUBDIRS) {
            val dir = File(root, sub)
            val names = dir.list() ?: continue
            for (name in names.sorted()) {
                val f = File(dir, name)
                if (!f.isFile) continue
                out.add(ModelFile(sub + "/" + name, f.length()))
            }
        }
        return out
    }

    private companion object {
        /** 与 ModelInstaller 里的同名私有常量保持一致（那边不可见，这里只能各写一份） */
        const val MODEL_ROOT_DIR = "enhance_models"
        const val STAMP_NAME = ".installed_v1"
        val SUBDIRS = listOf(EnhanceNative.RIFE_SUBDIR, EnhanceNative.UPSCALE_SUBDIR)
    }
}

/**
 * 线上实现：用 `logcat -d --pid=<本进程 pid> -t <行数>` 读本进程自己的最近日志，不需要 adb。
 * 阻塞调用，必须在 Dispatchers.IO 上用；读取失败 / 超时都抛异常，由采集器统一写成占位。
 */
class ProcessLogcatSource(
    private val pid: Int = Process.myPid(),
    private val timeoutSeconds: Long = 5L
) : LogcatSource {

    override fun readRecentLines(maxLines: Int): List<String> {
        val process = Runtime.getRuntime().exec(
            arrayOf("logcat", "-d", "--pid=" + pid, "-t", maxLines.toString())
        )
        try {
            val out = StringBuilder()
            // 子进程输出交给单独线程读：管道写满时 logcat 会阻塞在写上，
            // 本线程只负责带超时地等它退出，超时就销毁进程，不让采集卡死。
            val pump = Thread {
                try {
                    process.inputStream.bufferedReader().use { out.append(it.readText()) }
                } catch (t: Throwable) {
                    // 进程被销毁时读取中断属正常，交给下面的超时 / 退出码判断
                }
            }
            pump.isDaemon = true
            pump.start()
            if (!awaitExit(process, timeoutSeconds)) {
                throw IOException("read timeout (" + timeoutSeconds + " s)")
            }
            pump.join(PUMP_JOIN_MILLIS)
            val exit = process.exitValue()
            if (exit != 0) {
                val err = try {
                    process.errorStream.bufferedReader().use { it.readText() }.trim()
                } catch (t: Throwable) {
                    ""
                }
                throw IOException("logcat exit code " + exit + if (err.isEmpty()) "" else ": " + err)
            }
            return out.toString().split('\n')
        } finally {
            process.destroy()
        }
    }

    /** Process#waitFor(long, TimeUnit) 需要 API 26，这里用 exitValue 轮询兼容 API 24。 */
    private fun awaitExit(process: java.lang.Process, timeoutSeconds: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutSeconds * 1000L
        while (true) {
            try {
                process.exitValue()
                return true
            } catch (stillRunning: IllegalThreadStateException) {
                if (System.currentTimeMillis() >= deadline) return false
                try {
                    Thread.sleep(50L)
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
            }
        }
    }

    private companion object {
        const val PUMP_JOIN_MILLIS = 500L
    }
}

/** 线上装配：把四个平台实现接成一个采集器（调用方负责放到 Dispatchers.IO 上）。 */
fun androidDiagnosticsCollector(context: Context): DiagnosticsCollector = DiagnosticsCollector(
    device = AndroidDeviceInfoSource(),
    runtime = NativeEnhanceRuntimeSource(),
    models = InstalledModelInfoSource(context.applicationContext),
    logcat = ProcessLogcatSource()
)
