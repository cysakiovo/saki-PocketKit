package com.saki.videocut.enhance

import java.nio.ByteBuffer

/**
 * 补帧 / 超分原生接口（libenhance.so，ncnn + Vulkan，CPU 兜底）。
 *
 * 约定：
 * - 所有帧缓冲都是 RGB888（每像素 3 字节，行优先，w*h*3 字节）的 direct ByteBuffer，由调用方分配并复用。
 * - [interpolate] 输出尺寸与输入相同；[upscale] 输出尺寸为 round(w*scale) x round(h*scale)。
 * - 全部方法都是同步阻塞调用（native 内部还有一把全局 mutex 串行化），必须在后台线程
 *   （Dispatchers.IO / Dispatchers.Default）里调用，绝不能上主线程。
 * - 同一 kind 的模型同时只能有一份；[release] 之后可重新 [loadModel]。
 */
object EnhanceNative {

    const val KIND_RIFE = 1
    const val KIND_UPSCALE = 2

    const val BACKEND_NONE = 0
    const val BACKEND_VULKAN = 1
    const val BACKEND_CPU = 2

    /** modelDir 下的固定子目录名，与 assets/enhance/ 保持一致 */
    const val RIFE_SUBDIR = "rife-v4.6"
    const val UPSCALE_SUBDIR = "realesr-general-x4v3"

    @Volatile
    private var libLoaded = false

    @Volatile
    private var loadError: String? = null

    /**
     * 最近一次原生调用失败的原因（loadModel / 推理 / 抛异常）。
     * 之前 [lastError] 只在 so 加载失败时才有值，管线却拿它拼「推理失败：xxx」，永远拿到 null，
     * 报错等于没有信息量；现在每次失败都会写这里，成功则清空。
     */
    @Volatile
    private var opError: String? = null

    /** 加载 so 并初始化推理后端（Vulkan 不可用时留空，后续走 CPU）。线程安全，可重复调用。 */
    @Synchronized
    fun init(): Boolean {
        if (libLoaded) return true
        return try {
            System.loadLibrary("enhance")
            val ok = nativeInit()
            if (!ok) {
                loadError = "原生初始化失败（nativeInit 返回 false）"
            }
            libLoaded = ok
            ok
        } catch (t: Throwable) {
            loadError = t.message ?: t.javaClass.simpleName
            libLoaded = false
            false
        }
    }

    /** [init] 失败时抛中文 [EnhanceException]，避免调用方把 false 当成"可用"继续跑。 */
    fun initOrThrow() {
        if (!init()) {
            throw EnhanceException("原生推理库加载失败：" + (loadError ?: "未知原因"))
        }
    }

    private fun log(msg: String) {
        try {
            android.util.Log.w("EnhanceNative", msg)
        } catch (t: Throwable) {
            // JVM 单测环境下没有 android.util.Log，忽略即可
        }
    }

    /**
     * 统一包一层：so 没加载成功时不再抛 UnsatisfiedLinkError（Error，调用方 catch(Exception) 接不住），
     * 一律转成中文 [EnhanceException]。
     */
    private fun <T> guard(what: String, block: () -> T): T {
        if (!libLoaded) {
            val why = loadError?.let { "（" + it + "）" } ?: ""
            val msg = what + "失败：原生推理库未加载" + why
            opError = msg
            throw EnhanceException(msg)
        }
        return try {
            block()
        } catch (e: EnhanceException) {
            opError = e.message
            throw e
        } catch (t: Throwable) {
            val msg = what + "失败：" + (t.message ?: t.javaClass.simpleName)
            opError = msg
            throw EnhanceException(msg)
        }
    }

    fun loadModelSafe(kind: Int, modelDir: String, useVulkan: Boolean): Boolean {
        val ok = guard("加载模型") { loadModel(kind, modelDir, useVulkan) }
        // 原生只返回 bool，失败细节只在 logcat；这里把入参记下来，报错时才知道是路径还是模型本身的问题
        opError = if (ok) {
            null
        } else {
            "loadModel 返回 false（kind=" + kind + "，modelDir=" + modelDir +
                "，useVulkan=" + useVulkan + "）：模型文件缺失/为空、路径多套了一层子目录，或 ncnn 解析失败（详见 logcat: EnhanceNative）"
        }
        return ok
    }

    /**
     * 构建期是否编入 Vulkan（ENHANCE_ENABLE_VULKAN）。
     * so 未加载或查询失败一律按 false 处理：只试 CPU，不让管线卡在拿不到的开关上。
     */
    fun vulkanCompiledSafe(): Boolean {
        if (!libLoaded) return false
        return try {
            vulkanCompiled()
        } catch (t: Throwable) {
            log("vulkanCompiled() failed: " + (t.message ?: t.javaClass.simpleName))
            false
        }
    }

    /** 一次加载尝试：哪个候选目录、用不用 Vulkan。 */
    data class LoadAttempt(val modelDir: String, val useVulkan: Boolean)

    /**
     * 「候选目录 × [Vulkan, CPU]」的尝试顺序（纯函数，无副作用，便于单测）。
     * - 构建期编入了 Vulkan：每个目录先试 Vulkan 再试 CPU；
     * - 没编入（ENHANCE_ENABLE_VULKAN=OFF）：原生层两种入参都会退回 CPU 自检，
     *   useVulkan=true 等于把同一个目录的自检白跑第二遍，直接跳过。
     */
    fun loadModelAttempts(modelDirs: List<String>, vulkanCompiled: Boolean): List<LoadAttempt> {
        val out = ArrayList<LoadAttempt>(modelDirs.size * 2)
        for (dir in modelDirs) {
            if (vulkanCompiled) out.add(LoadAttempt(dir, true))
            out.add(LoadAttempt(dir, false))
        }
        return out
    }

    fun backendSafe(kind: Int): Int = guard("查询推理后端") { backend(kind) }

    /** C3：设置 CPU 推理线程数：n > 0 手动指定，n <= 0 回「自动」（按物理大核数规划）；下一次 loadModel 生效。 */
    fun setThreadsSafe(n: Int) {
        guard("设置推理线程数") { setThreads(n) }
    }

    /** C3：当前生效的线程数（自动规划后的实际值）；so 未加载或查询失败返回 0。 */
    fun effectiveThreadsSafe(): Int = if (!libLoaded) 0 else try {
        effectiveThreads()
    } catch (t: Throwable) {
        log("effectiveThreads() failed: " + (t.message ?: t.javaClass.simpleName))
        0
    }

    /** C3：检测到的逻辑核数（手动线程选项的 N）；so 未加载或查询失败返回 0。 */
    fun detectedCoresSafe(): Int = if (!libLoaded) 0 else try {
        detectedCores()
    } catch (t: Throwable) {
        log("detectedCores() failed: " + (t.message ?: t.javaClass.simpleName))
        0
    }

    /** C3：CPU 是否支持 ARMv8.2 半精度（asimdhp）；不支持时 UI 置灰 fp16 开关并写明原因。 */
    fun fp16SupportedSafe(): Boolean = if (!libLoaded) false else try {
        fp16Supported()
    } catch (t: Throwable) {
        log("fp16Supported() failed: " + (t.message ?: t.javaClass.simpleName))
        false
    }

    /** C3：开启 / 关闭超分 CPU fp16（默认关闭）；下一次 loadModel 生效。 */
    fun setFp16Safe(on: Boolean) {
        guard("设置超分 fp16") { setFp16(on) }
    }

    /** C3：native 侧当前是否真的按 fp16 跑。 */
    fun fp16EnabledSafe(): Boolean = if (!libLoaded) false else try {
        fp16Enabled()
    } catch (t: Throwable) {
        log("fp16Enabled() failed: " + (t.message ?: t.javaClass.simpleName))
        false
    }

    /** C3：本次 loadModel 是否因误差超阈值自动回退到 fp32。 */
    fun fp16FallbackTriggeredSafe(): Boolean = if (!libLoaded) false else try {
        fp16FallbackTriggered()
    } catch (t: Throwable) {
        log("fp16FallbackTriggered() failed: " + (t.message ?: t.javaClass.simpleName))
        false
    }

    /** C3：清掉回退标记（UI 已经提示给用户之后调用）。 */
    fun clearFp16FallbackSafe() {
        if (!libLoaded) return
        try {
            clearFp16Fallback()
        } catch (t: Throwable) {
            log("clearFp16Fallback() failed: " + (t.message ?: t.javaClass.simpleName))
        }
    }

    fun setTileSizeSafe(px: Int) {
        guard("设置超分分块") { setTileSize(px) }
    }

    fun interpolateSafe(a: ByteBuffer, b: ByteBuffer, t: Float, out: ByteBuffer, w: Int, h: Int): Boolean {
        val ok = guard("补帧推理") { interpolate(a, b, t, out, w, h) }
        if (!ok) opError = "interpolate 返回 false（" + w + "x" + h + "，t=" + t + "）：模型未加载、尺寸不是偶数或显存/内存不足"
        return ok
    }

    fun upscaleSafe(src: ByteBuffer, w: Int, h: Int, scale: Float, out: ByteBuffer): Boolean {
        val ok = guard("超分推理") { upscale(src, w, h, scale, out) }
        if (!ok) opError = "upscale 返回 false（" + w + "x" + h + "，scale=" + scale + "）：模型未加载、输出缓冲过小或内存不足"
        return ok
    }

    /** 释放模型；失败只记日志，绝不让异常逃到主线程。 */
    fun releaseSafe(kind: Int) {
        if (!libLoaded) return
        try {
            release(kind)
        } catch (t: Throwable) {
            log("release($kind) failed: " + (t.message ?: t.javaClass.simpleName))
        }
    }

    fun available(): Boolean = libLoaded

    /** 最近一次失败原因：优先本次操作失败（[opError]），否则是 so 加载失败（[loadError]）。 */
    fun lastError(): String? = opError ?: loadError

    private external fun nativeInit(): Boolean

    /** 加载模型；useVulkan=false 时强制 CPU。返回是否成功；失败时 [lastError] 会带上入参与原因。 */
    external fun loadModel(kind: Int, modelDir: String, useVulkan: Boolean): Boolean

    /** 构建期是否编入 Vulkan（ENHANCE_ENABLE_VULKAN=OFF 时为 false，此时只会走 CPU） */
    external fun vulkanCompiled(): Boolean

    /** 某模型当前实际后端：BACKEND_* */
    external fun backend(kind: Int): Int

    /** CPU 推理线程数：n > 0 手动指定，n <= 0 回「自动」（按物理大核数规划，夹在 1..8）；下一次 loadModel 生效 */
    external fun setThreads(n: Int)

    /** C3：当前生效的线程数（自动规划后的实际值） */
    external fun effectiveThreads(): Int

    /** C3：检测到的逻辑核数（手动线程选项的 N），接口不可用时返回 0 */
    external fun detectedCores(): Int

    /** C3：CPU 是否支持 ARMv8.2 半精度（asimdhp） */
    external fun fp16Supported(): Boolean

    /** C3：开启 / 关闭超分 CPU fp16（默认关闭）；下一次 loadModel 生效 */
    external fun setFp16(on: Boolean)

    /** C3：native 侧当前是否真的按 fp16 跑 */
    external fun fp16Enabled(): Boolean

    /** C3：本次 loadModel 是否因误差超阈值自动回退到 fp32 */
    external fun fp16FallbackTriggered(): Boolean

    /** C3：清掉回退标记 */
    external fun clearFp16Fallback()

    /** 超分分块边长（像素，0=不分块），默认 256；重叠固定 16 */
    external fun setTileSize(px: Int)

    /** RIFE 补帧：t in [0,1]，t≈0 输出帧 a，t≈1 输出帧 b。w/h 必须为偶数（内部自动 padding）。 */
    external fun interpolate(a: ByteBuffer, b: ByteBuffer, t: Float, out: ByteBuffer, w: Int, h: Int): Boolean

    /** 超分：模型固定 4x，内部再缩放到 scale（1.5 / 2.0）。out 容量必须 >= round(w*scale)*round(h*scale)*3 */
    external fun upscale(src: ByteBuffer, w: Int, h: Int, scale: Float, out: ByteBuffer): Boolean

    /** 释放模型与显存；kind=0 表示全部 */
    external fun release(kind: Int)
}
