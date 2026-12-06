package com.saki.videocut.enhance

import java.io.File

/** 源视频探测结果 */
data class SourceInfo(
    val width: Int,
    val height: Int,
    /** MediaFormat 的 rotation-degrees，0/90/180/270 */
    val rotation: Int,
    /** 由前 N 个样本时间戳算出的平均帧率 */
    val fps: Float,
    /** MediaFormat 标称帧率（缺失时等于 fps） */
    val nominalFps: Float,
    /** 时间戳抖动明显，判为可变帧率 */
    val isVfr: Boolean,
    val durationMs: Long,
    val videoBitrate: Long,
    val hasAudio: Boolean,
    val codecName: String,
    /** 参与帧率统计的样本数 */
    val sampleCount: Int
)

/** 一次补帧/增强任务 */
data class EnhanceJob(
    val input: File,
    /** 目标帧率；0 表示不补帧 */
    val targetFps: Float = 0f,
    /** 超分倍率；0 表示不超分，支持 1.5 / 2.0 */
    val upscaleFactor: Float = 0f,
    /** 超分时是否做轻度去噪（相邻帧融合） */
    val denoise: Boolean = false,
    /** 只处理开头这么多秒；0 表示全片 */
    val previewSeconds: Int = 0,
    val startMs: Long = 0L,
    /** -1 表示到结尾 */
    val endMs: Long = -1L,
    /** 输出文件；null 时由管线写到 exports 目录 */
    val output: File? = null
)

/** 微基准结果 */
data class BenchmarkResult(
    val ok: Boolean,
    /** 单帧（合成帧或超分帧）平均耗时，毫秒 */
    val msPerFrame: Float,
    val backend: Int,
    val message: String
)

/** 任务预估 */
data class EnhanceEstimate(
    val srcFps: Float,
    val dstFps: Float,
    /** 每秒需要合成的帧数 = dst - gcd(src, dst) */
    val syntheticPerSecond: Int,
    val totalOutFrames: Int,
    val totalSyntheticFrames: Int,
    val seconds: Float,
    val outWidth: Int,
    val outHeight: Int,
    val estBytes: Long
)

interface EnhancePipeline {
    suspend fun probe(input: File): SourceInfo

    /** 跑 frames 帧微基准，返回实测单帧耗时 */
    suspend fun benchmark(input: File, job: EnhanceJob, frames: Int = 10): BenchmarkResult

    /** 执行任务，返回输出文件。取消时抛 CancellationException 并清理临时文件。 */
    suspend fun run(job: EnhanceJob, onProgress: (Float) -> Unit): File

    fun cancel()
}

/** 纯计算工具，无 Android 依赖，可在 JVM 单测里直接用 */
object EnhanceMath {

    fun gcd(a: Int, b: Int): Int {
        var x = a.coerceAtLeast(0)
        var y = b.coerceAtLeast(0)
        while (y != 0) {
            val t = x % y
            x = y
            y = t
        }
        return if (x == 0) 1 else x
    }

    /** 每秒需合成帧数。src/dst 以 0.1 为单位取整比较，避免浮点误差。 */
    fun syntheticPerSecond(srcFps: Float, dstFps: Float): Int {
        val s = Math.round(srcFps * 10f)
        val d = Math.round(dstFps * 10f)
        if (s <= 0 || d <= s) return 0
        return (d - gcd(s, d)) / 10
    }

    fun outputSize(info: SourceInfo, upscaleFactor: Float): Pair<Int, Int> {
        // rotation 90/270 时输出宽高要交换；超分与不超分两条分支都必须处理
        val swapped = info.rotation == 90 || info.rotation == 270
        val w = if (swapped) info.height else info.width
        val h = if (swapped) info.width else info.height
        val scale = if (upscaleFactor > 0f) upscaleFactor else 1f
        // 输出按偶数对齐，编码器要求
        val ow = (Math.round(w * scale) / 2) * 2
        val oh = (Math.round(h * scale) / 2) * 2
        return ow.coerceAtLeast(2) to oh.coerceAtLeast(2)
    }

    fun estimate(
        info: SourceInfo,
        job: EnhanceJob,
        msPerFrame: Float,
        videoBitrate: Long
    ): EnhanceEstimate {
        val src = if (info.fps > 0f) info.fps else 30f
        val dst = if (job.targetFps > src) job.targetFps else src
        var durationMs = if (job.endMs > job.startMs) job.endMs - job.startMs else info.durationMs - job.startMs
        if (job.previewSeconds > 0) durationMs = minOf(durationMs, job.previewSeconds * 1000L)
        durationMs = durationMs.coerceAtLeast(0L)
        val outFrames = Math.round(dst * durationMs / 1000f).toInt()
        val synth = syntheticPerSecond(src, dst)
        val totalSynth = Math.round(synth * durationMs / 1000f).toInt()
        val (ow, oh) = outputSize(info, job.upscaleFactor)
        // 超分帧数 = 全部输出帧；补帧帧数 = 需合成帧数
        val heavy = (if (job.upscaleFactor > 0f) outFrames else 0) + (if (job.targetFps > src) totalSynth else 0)
        val seconds = heavy * msPerFrame / 1000f
        val pixRatio = (ow.toLong() * oh.toLong()).toDouble() / (info.width.toLong() * info.height.toLong()).coerceAtLeast(1L)
        val fpsRatio = dst.toDouble() / src.toDouble()
        val base = if (videoBitrate > 0) videoBitrate else 2_000_000L
        val est = (base * pixRatio * fpsRatio).toLong().coerceAtMost(base * 8)
        return EnhanceEstimate(
            srcFps = src,
            dstFps = dst,
            syntheticPerSecond = synth,
            totalOutFrames = outFrames,
            totalSyntheticFrames = totalSynth,
            seconds = seconds,
            outWidth = ow,
            outHeight = oh,
            estBytes = est * durationMs / 1000L / 8L + 128 * 1024L
        )
    }
}
