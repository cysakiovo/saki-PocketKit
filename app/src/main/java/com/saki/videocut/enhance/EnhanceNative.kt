package com.saki.videocut.enhance

import java.nio.ByteBuffer

/**
 * 补帧 / 超分原生接口（libenhance.so，ncnn + Vulkan，CPU 兜底）。
 *
 * 约定：
 * - 所有帧缓冲都是 RGB888（每像素 3 字节，行优先，w*h*3 字节）的 direct ByteBuffer，由调用方分配并复用。
 * - [interpolate] 输出尺寸与输入相同；[upscale] 输出尺寸为 round(w*scale) x round(h*scale)。
 * - 全部方法都是同步阻塞调用，必须在后台线程（Dispatchers.Default）里调用。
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
            throw EnhanceException(what + "失败：原生推理库未加载" + why)
        }
        return try {
            block()
        } catch (e: EnhanceException) {
            throw e
        } catch (t: Throwable) {
            throw EnhanceException(what + "失败：" + (t.message ?: t.javaClass.simpleName))
        }
    }

    fun loadModelSafe(kind: Int, modelDir: String, useVulkan: Boolean): Boolean =
        guard("加载模型") { loadModel(kind, modelDir, useVulkan) }

    fun backendSafe(kind: Int): Int = guard("查询推理后端") { backend(kind) }

    fun setThreadsSafe(n: Int) {
        guard("设置推理线程数") { setThreads(n) }
    }

    fun setTileSizeSafe(px: Int) {
        guard("设置超分分块") { setTileSize(px) }
    }

    fun interpolateSafe(a: ByteBuffer, b: ByteBuffer, t: Float, out: ByteBuffer, w: Int, h: Int): Boolean =
        guard("补帧推理") { interpolate(a, b, t, out, w, h) }

    fun upscaleSafe(src: ByteBuffer, w: Int, h: Int, scale: Float, out: ByteBuffer): Boolean =
        guard("超分推理") { upscale(src, w, h, scale, out) }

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

    fun lastError(): String? = loadError

    private external fun nativeInit(): Boolean

    /** 加载模型；useVulkan=false 时强制 CPU。返回是否成功（失败时 [lastError] 不变，详见日志）。 */
    external fun loadModel(kind: Int, modelDir: String, useVulkan: Boolean): Boolean

    /** 某模型当前实际后端：BACKEND_* */
    external fun backend(kind: Int): Int

    /** CPU 推理线程数（默认 4） */
    external fun setThreads(n: Int)

    /** 超分分块边长（像素，0=不分块），默认 256；重叠固定 16 */
    external fun setTileSize(px: Int)

    /** RIFE 补帧：t in [0,1]，t≈0 输出帧 a，t≈1 输出帧 b。w/h 必须为偶数（内部自动 padding）。 */
    external fun interpolate(a: ByteBuffer, b: ByteBuffer, t: Float, out: ByteBuffer, w: Int, h: Int): Boolean

    /** 超分：模型固定 4x，内部再缩放到 scale（1.5 / 2.0）。out 容量必须 >= round(w*scale)*round(h*scale)*3 */
    external fun upscale(src: ByteBuffer, w: Int, h: Int, scale: Float, out: ByteBuffer): Boolean

    /** 释放模型与显存；kind=0 表示全部 */
    external fun release(kind: Int)
}
