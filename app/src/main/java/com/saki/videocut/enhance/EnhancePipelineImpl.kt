package com.saki.videocut.enhance

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import com.saki.videocut.data.LocalStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min

/**
 * 增强输出分辨率上限：按「长边 / 短边」判断，不把宽高写死在横屏方向。
 * 横屏 4K（3840x2160）与竖屏 4K（2160x3840）都允许；4096x2160、2160x4096 等超长边拒绝。
 */
internal const val MAX_OUT_LONG_SIDE = 3840
internal const val MAX_OUT_SHORT_SIDE = 2160

/** 输出尺寸（宽 x 高）是否在上限内；宽高任一非法直接拒绝。 */
internal fun fitsOutputFrameLimit(width: Int, height: Int): Boolean {
    if (width <= 0 || height <= 0) return false
    return max(width, height) <= MAX_OUT_LONG_SIDE && min(width, height) <= MAX_OUT_SHORT_SIDE
}

/**
 * 增强管线实现：解码 -> （超分）-> （补帧）-> 编码，单线程顺序执行。
 *
 * 全程只持有相邻两源帧 + 一个输出帧，direct ByteBuffer 预分配并复用。
 * 取消或异常时释放 codec / muxer、删除临时文件，不留损坏文件。
 */
class EnhancePipelineImpl(private val context: Context) : EnhancePipeline {

    @Volatile
    private var cancelled = false

    override fun cancel() {
        cancelled = true
    }

    /**
     * 发热保护每输出一帧都要问一次温度；getSystemService 走 Binder，逐帧调用纯属浪费，
     * 这里缓存一份（Application 级 Context，生命周期与进程一致，不会泄漏 Activity）。
     */
    private val powerManager: PowerManager? by lazy {
        try {
            context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun probe(input: File): SourceInfo = withContext(Dispatchers.IO) {
        try {
            VideoDecoder.probe(input)
        } catch (e: CancellationException) {
            throw e
        } catch (e: EnhanceException) {
            throw e
        } catch (t: Throwable) {
            throw EnhanceException("视频信息读取失败：" + (t.message ?: t.javaClass.simpleName))
        }
    }

    override suspend fun benchmark(input: File, job: EnhanceJob, frames: Int): BenchmarkResult =
        withContext(Dispatchers.IO) {
            try {
                benchmarkInternal(input, job, frames)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                // UnsatisfiedLinkError / OutOfMemoryError 这类 Error 也必须转成中文结果，不能逃到主线程
                BenchmarkResult(
                    false,
                    0f,
                    EnhanceNative.BACKEND_NONE,
                    "基准测试失败：" + (t.message ?: t.javaClass.simpleName)
                )
            }
        }

    override suspend fun run(job: EnhanceJob, onProgress: (Float) -> Unit): File =
        withContext(Dispatchers.IO) {
            // 息屏后 CPU 可能被挂起：整个处理周期持有 PARTIAL_WAKE_LOCK。
            // 纯 CPU 推理可能远慢于预估，所以用短租约 + 进度回调续期，完成 / 取消 / 失败都在 finally 里释放。
            val wakeLock = createWakeLock()
            wakeLock.acquire()
            val reportProgress: (Float) -> Unit = { progress ->
                wakeLock.renew()
                onProgress(progress)
            }
            try {
                try {
                    runInternal(job, reportProgress)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: EnhanceException) {
                    throw e
                } catch (t: Throwable) {
                    // MediaCodec 的 IllegalStateException / CodecException、UnsatisfiedLinkError、
                    // OutOfMemoryError 全部在这里收口成中文错误，绝不让异常逃到主线程。
                    throw EnhanceException("增强处理失败：" + (t.message ?: t.javaClass.simpleName))
                }
            } finally {
                wakeLock.release()
            }
        }

    /** 拿不到 WakeLock（系统服务异常等）时 handle 传 null，租约对象照常工作但什么都不持有 */
    private fun createWakeLock(): EnhanceWakeLock {
        val pm = powerManager
        val handle = if (pm == null) null else try {
            val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SakiVideoCut:enhance")
            lock.setReferenceCounted(false)
            object : WakeLockHandle {
                override fun acquire(timeoutMs: Long) {
                    lock.acquire(timeoutMs)
                }

                override fun release() {
                    if (lock.isHeld) lock.release()
                }
            }
        } catch (_: Throwable) {
            null
        }
        return EnhanceWakeLock(handle)
    }

    // ------------------------------------------------------------------ 基准测试

    /** 微基准：解码开头若干帧，实测单帧推理耗时；任何失败都返回 ok=false，不抛异常 */
    private suspend fun benchmarkInternal(
        input: File,
        job: EnhanceJob,
        frames: Int
    ): BenchmarkResult {
        var decoder: VideoDecoder? = null
        try {
            if (!input.isFile) return failBenchmark("输入文件不存在")
            val info = VideoDecoder.probe(input)
            val needRife = job.targetFps > info.fps + FPS_TOLERANCE
            val needUpscale = job.upscaleFactor > 0f
            if (!needRife && !needUpscale) return failBenchmark("未选择补帧或超分，无需基准测试")
            if (needUpscale && !isSupportedScale(job.upscaleFactor)) {
                return failBenchmark("不支持的超分倍率：" + job.upscaleFactor)
            }

            val modelRoot = try {
                ModelInstaller.ensure(context)
            } catch (e: IOException) {
                return failBenchmark("模型文件准备失败：" + (e.message ?: "未知错误"))
            }
            if (!EnhanceNative.init()) {
                return failBenchmark("原生推理库加载失败：" + (EnhanceNative.lastError() ?: "未知原因"))
            }
            if (needRife && !loadModel(EnhanceNative.KIND_RIFE, modelRoot, EnhanceNative.RIFE_SUBDIR)) {
                return failBenchmark("补帧模型加载失败，请确认模型文件完整（" + modelRoot.absolutePath + "）：" + (EnhanceNative.lastError() ?: "原生未给出原因"))
            }
            if (needUpscale &&
                !loadModel(EnhanceNative.KIND_UPSCALE, modelRoot, EnhanceNative.UPSCALE_SUBDIR)
            ) {
                return failBenchmark("超分模型加载失败，请确认模型文件完整（" + modelRoot.absolutePath + "）：" + (EnhanceNative.lastError() ?: "原生未给出原因"))
            }

            val count = frames.coerceIn(1, 60)
            val scale = if (needUpscale) job.upscaleFactor else 0f
            val endMs = effectiveEndMs(job)
            decoder = VideoDecoder(input, job.startMs, endMs)
            decoder.start()
            val srcW = decoder.outWidth
            val srcH = decoder.outHeight
            val work = workSize(srcW, srcH, scale)
            val workW = work.first
            val workH = work.second
            val scratch = PixelConvert.Scratch()

            val srcA = newFrame(srcW * srcH * 3)
            val srcB = newFrame(srcW * srcH * 3)
            if (decoder.readFrame(srcA) < 0L) return failBenchmark("无法解码出视频帧")
            if (decoder.readFrame(srcB) < 0L) {
                // 只有一帧时用同一帧顶替，基准结果仍然有效
                PixelConvert.copyRgb(srcA, srcB, srcW * srcH * 3)
            }

            var total = 0f
            val parts = StringBuilder()
            var bufA = srcA
            var bufB = srcB
            var bufW = srcW
            var bufH = srcH

            if (needUpscale) {
                val upW = upDim(srcW, scale)
                val upH = upDim(srcH, scale)
                val upA = newFrame(upW * upH * 3)
                val upB = newFrame(upW * upH * 3)
                if (!EnhanceNative.upscaleSafe(srcA, srcW, srcH, scale, upA)) {
                    return failBenchmark("超分推理失败：" + (EnhanceNative.lastError() ?: "未知原因"))
                }
                if (!EnhanceNative.upscaleSafe(srcB, srcW, srcH, scale, upB)) {
                    return failBenchmark("超分推理失败：" + (EnhanceNative.lastError() ?: "未知原因"))
                }
                val t0 = System.nanoTime()
                for (i in 0 until count) {
                    checkCancelled()
                    if (!EnhanceNative.upscaleSafe(srcA, srcW, srcH, scale, upA)) {
                        return failBenchmark("超分推理失败：" + (EnhanceNative.lastError() ?: "未知原因"))
                    }
                }
                val ms = (System.nanoTime() - t0) / 1_000_000f / count
                total += ms
                parts.append("超分 ").append(numText(ms.toDouble())).append(" 毫秒")
                bufA = upA
                bufB = upB
                bufW = upW
                bufH = upH
            }

            if (needRife) {
                if (bufW != workW || bufH != workH) {
                    val workA = newFrame(workW * workH * 3)
                    val workB = newFrame(workW * workH * 3)
                    PixelConvert.scaleRgb(bufA, bufW, bufH, workA, workW, workH, scratch)
                    PixelConvert.scaleRgb(bufB, bufW, bufH, workB, workW, workH, scratch)
                    bufA = workA
                    bufB = workB
                }
                val out = newFrame(workW * workH * 3)
                if (!EnhanceNative.interpolateSafe(bufA, bufB, 0.5f, out, workW, workH)) {
                    return failBenchmark("补帧推理失败：" + (EnhanceNative.lastError() ?: "未知原因"))
                }
                val t0 = System.nanoTime()
                for (i in 0 until count) {
                    checkCancelled()
                    if (!EnhanceNative.interpolateSafe(bufA, bufB, 0.5f, out, workW, workH)) {
                        return failBenchmark("补帧推理失败：" + (EnhanceNative.lastError() ?: "未知原因"))
                    }
                }
                val ms = (System.nanoTime() - t0) / 1_000_000f / count
                total += ms
                if (parts.isNotEmpty()) parts.append("，")
                parts.append("补帧 ").append(numText(ms.toDouble())).append(" 毫秒")
            }

            val backend = combinedBackend(needRife, needUpscale)
            val suffix = if (backend == EnhanceNative.BACKEND_CPU) "（已回退 CPU）" else "（Vulkan 加速）"
            val detail = if (parts.isEmpty()) "" else "：" + parts.toString()
            return BenchmarkResult(
                true,
                total,
                backend,
                "实测单帧 " + numText(total.toDouble()) + " 毫秒" + detail + suffix
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return failBenchmark(e.message ?: "基准测试异常")
        } finally {
            try {
                decoder?.close()
            } catch (_: Exception) {
            }
            // 基准只加载不卸载的话，ncnn 权重会一直挂在进程里（几十 MB），
            // 之后真正 run() 还要再加载一遍；kind=0 表示释放全部模型。
            EnhanceNative.releaseSafe(0)
        }
    }

    private fun failBenchmark(message: String): BenchmarkResult =
        BenchmarkResult(false, 0f, EnhanceNative.BACKEND_NONE, message)

    /** 任一所需模型没跑在 Vulkan 上就报 CPU */
    private fun combinedBackend(needRife: Boolean, needUpscale: Boolean): Int {
        if (needRife && EnhanceNative.backendSafe(EnhanceNative.KIND_RIFE) != EnhanceNative.BACKEND_VULKAN) {
            return EnhanceNative.BACKEND_CPU
        }
        if (needUpscale &&
            EnhanceNative.backendSafe(EnhanceNative.KIND_UPSCALE) != EnhanceNative.BACKEND_VULKAN
        ) {
            return EnhanceNative.BACKEND_CPU
        }
        return EnhanceNative.BACKEND_VULKAN
    }

    /**
     * 加载模型。
     *
     * 原生 loadModel 把入参 modelDir 当成「模型根目录」，自己再拼一层子目录：
     * dir = modelDir + "/" + (isRife ? "rife-v4.6" : "realesr-general-x4v3")，
     * 然后才找 dir/flownet.param、dir/flownet.bin（app/src/main/cpp/enhance_core.cpp:239-248）。
     * 所以必须先传 root；旧实现传的是 root/子目录，原生拼出 root/子目录/子目录/flownet.param，
     * 文件不存在 → fileNonEmpty 失败 → loadModel 返回 false（真机「补帧模型加载失败」的真凶）。
     *
     * 第 2 个候选 root/子目录 只为兼容「把 modelDir 当模型目录本身」的旧原生实现，
     * 顺序固定：先根目录，再子目录；每个目录先 Vulkan 后 CPU。
     * 构建期没编入 Vulkan（ENHANCE_ENABLE_VULKAN=OFF）时只试 CPU：
     * 原生层对 useVulkan=true 也会退回 CPU，等于把同一个目录的自检白跑第二遍。
     */
    private fun loadModel(kind: Int, modelRoot: File, subdir: String): Boolean {
        // 先校验模型文件成对存在且非空：缺文件时 ncnn 侧会返回错误码，旧版本甚至直接崩。
        if (!ModelInstaller.modelFilesReady(modelRoot, subdir)) {
            throw EnhanceException(
                "模型文件缺失或为空：" + File(modelRoot, subdir).absolutePath + "，请重新安装模型"
            )
        }
        val attempts = EnhanceNative.loadModelAttempts(
            ModelInstaller.nativeModelDirCandidates(modelRoot, subdir),
            EnhanceNative.vulkanCompiledSafe()
        )
        for (attempt in attempts) {
            // 每次尝试前先释放，避免上一轮失败的半成品权重留在原生全局对象里
            EnhanceNative.releaseSafe(kind)
            if (EnhanceNative.loadModelSafe(kind, attempt.modelDir, attempt.useVulkan)) return true
        }
        EnhanceNative.releaseSafe(kind)
        return false
    }

    // ------------------------------------------------------------------ 主流程

    private suspend fun runInternal(job: EnhanceJob, onProgress: (Float) -> Unit): File {
        cancelled = false
        val input = job.input
        if (!input.isFile) throw EnhanceException("输入文件不存在：" + input.absolutePath)
        val info = VideoDecoder.probe(input)

        val srcFps = if (info.fps > 0f) info.fps else DEFAULT_FPS
        val interpolate = job.targetFps > 0f
        if (interpolate) {
            if (job.targetFps <= srcFps + FPS_TOLERANCE) {
                throw EnhanceException(
                    "目标帧率必须高于源帧率（源 " + numText(srcFps.toDouble()) + "）"
                )
            }
            if (job.targetFps > MAX_TARGET_FPS) {
                throw EnhanceException("目标帧率不能超过 120")
            }
        }
        val scale = job.upscaleFactor
        if (scale > 0f && !isSupportedScale(scale)) {
            throw EnhanceException("不支持的超分倍率：" + scale + "（仅支持 1.5 与 2）")
        }
        val outFps = if (interpolate) job.targetFps else srcFps

        // 输出尺寸：先按旋转转正，再超分，最后对齐到偶数（编码器要求）
        val rotW = PixelConvert.rotatedWidth(info.width, info.height, info.rotation)
        val rotH = PixelConvert.rotatedHeight(info.width, info.height, info.rotation)
        val work = workSize(rotW, rotH, scale)
        val workW = work.first
        val workH = work.second
        // 竖屏视频也要放行：按长边/短边判断（2160x3840 是竖屏 4K，不应被 3840x2160 的写死方向误杀）
        if (!fitsOutputFrameLimit(workW, workH)) {
            throw EnhanceException(
                "输出分辨率超过 4K 上限：" + workW + "x" + workH +
                    "（要求长边 ≤ " + MAX_OUT_LONG_SIDE + "、短边 ≤ " + MAX_OUT_SHORT_SIDE + "）"
            )
        }
        // 原生内存预算守卫：超分会额外分配 4x 的整图 u8 中间缓冲（1080p 约 99.5MB）外加 ncnn blob，
        // 补帧会分配三张 padded 帧；超预算时在 native 层 std::bad_alloc / SIGSEGV，Kotlin catch 不住，
        // 所以必须在分配之前拒绝。
        if (scale > 0f && !fitsUpscaleBudget(rotW, rotH, scale, ENHANCE_DEFAULT_BUDGET_BYTES)) {
            throw EnhanceException(
                "视频分辨率过高，建议先降到 720P 再增强（" + rotW + "x" + rotH +
                    " × " + scale + "x 超出内存预算）"
            )
        }
        if (interpolate && !fitsInterpolateBudget(rotW, rotH, ENHANCE_DEFAULT_BUDGET_BYTES)) {
            throw EnhanceException(
                "视频分辨率过高，建议先降到 720P 再补帧（" + rotW + "x" + rotH + " 超出内存预算）"
            )
        }

        val endMs = effectiveEndMs(job)
        val durationMs = durationMsOf(info, job, endMs)
        val bitrate = targetBitrate(info, rotW, rotH, workW, workH, srcFps, outFps)
        val estimate = EnhanceMath.estimate(info, job, 0f, info.videoBitrate)
        val estBytes = max(estimate.estBytes, estimateBytes(info, input, bitrate, durationMs))

        val tempDir = LocalStore.temp(context)
        tempDir.mkdirs()
        val tempFile = LocalStore.uniqueFile(tempDir, "enhance_" + System.currentTimeMillis() + ".mp4")
        val finalFile = resolveOutput(job, outFps, scale)
        if (sameFile(finalFile, input)) {
            throw EnhanceException("输出不能覆盖原视频，已取消处理：" + input.absolutePath)
        }
        if (sameFile(tempFile, input)) {
            throw EnhanceException("临时文件不能与原视频同名，已取消处理")
        }
        checkSpace(tempDir, estBytes)

        var decoder: VideoDecoder? = null
        var encoder: VideoEncoder? = null
        var succeeded = false
        try {
            checkCancelled()
            val modelRoot = try {
                ModelInstaller.ensure(context)
            } catch (e: IOException) {
                throw EnhanceException("模型文件准备失败：" + (e.message ?: "未知错误"))
            }
            if (!EnhanceNative.init()) {
                throw EnhanceException("原生推理库加载失败：" + (EnhanceNative.lastError() ?: "未知原因"))
            }
            if (interpolate && !loadModel(EnhanceNative.KIND_RIFE, modelRoot, EnhanceNative.RIFE_SUBDIR)) {
                throw EnhanceException("补帧模型加载失败，请确认模型文件完整（" + modelRoot.absolutePath + "）：" + (EnhanceNative.lastError() ?: "原生未给出原因"))
            }
            if (scale > 0f &&
                !loadModel(EnhanceNative.KIND_UPSCALE, modelRoot, EnhanceNative.UPSCALE_SUBDIR)
            ) {
                throw EnhanceException("超分模型加载失败，请确认模型文件完整（" + modelRoot.absolutePath + "）：" + (EnhanceNative.lastError() ?: "原生未给出原因"))
            }
            // 显式设置推理分块：原生默认 256，但只有显式设置才能让上面的预算模型成立。
            if (scale > 0f) {
                EnhanceNative.setTileSizeSafe(
                    suggestTileSize(rotW, rotH, scale, ENHANCE_DEFAULT_BUDGET_BYTES)
                )
            }

            val videoDecoder = VideoDecoder(input, job.startMs, endMs)
            decoder = videoDecoder
            try {
                videoDecoder.start()
            } catch (e: EnhanceException) {
                throw e
            } catch (t: Throwable) {
                throw EnhanceException("解码器启动失败：" + (t.message ?: t.javaClass.simpleName))
            }
            if (videoDecoder.outWidth != rotW || videoDecoder.outHeight != rotH) {
                throw EnhanceException("解码尺寸与探测结果不一致")
            }
            val videoEncoder = try {
                VideoEncoder(
                    tempFile,
                    workW,
                    workH,
                    outFps,
                    bitrate,
                    videoDecoder.matrix,
                    audioSource = if (info.hasAudio) input else null,
                    audioStartMs = job.startMs,
                    audioEndMs = endMs
                )
            } catch (e: EnhanceException) {
                throw e
            } catch (t: Throwable) {
                throw EnhanceException("编码器初始化失败：" + (t.message ?: t.javaClass.simpleName))
            }
            encoder = videoEncoder

            val totalOut = max(1, estimate.totalOutFrames)
            val frames = try {
                SourceFrames(rotW, rotH, workW, workH, scale, PixelConvert.Scratch())
            } catch (e: EnhanceException) {
                throw e
            } catch (t: Throwable) {
                throw EnhanceException(
                    "内存不足，无法分配帧缓冲（" + rotW + "x" + rotH + "），建议先降到 720P 再增强"
                )
            }
            val scene = SceneDetector()
            val tailLimitUs = if (endMs > job.startMs) {
                (endMs - job.startMs) * 1000L
            } else {
                Long.MAX_VALUE
            }
            if (interpolate) {
                runInterpolate(
                    videoDecoder, videoEncoder, frames, job.targetFps, job.denoise, scene,
                    totalOut, tailLimitUs, onProgress
                )
            } else {
                runPassthrough(
                    videoDecoder, videoEncoder, frames, job.denoise, scene, totalOut, onProgress
                )
            }
            try {
                videoEncoder.finish()
            } catch (e: EnhanceException) {
                throw e
            } catch (t: Throwable) {
                throw EnhanceException("编码收尾失败：" + (t.message ?: t.javaClass.simpleName))
            }
            moveTo(tempFile, finalFile)
            succeeded = true
            onProgress(1f)
            return finalFile
        } finally {
            try {
                decoder?.close()
            } catch (_: Exception) {
            }
            try {
                encoder?.close()
            } catch (_: Exception) {
            }
            try {
                EnhanceNative.releaseSafe(0)
            } catch (_: Throwable) {
            }
            if (!succeeded) {
                tempFile.delete()
            }
        }
    }

    /**
     * 补帧主循环：输出第 k 帧时刻 T = k / 目标帧率，
     * 找相邻源帧 i、i+1 使 pts(i) <= T < pts(i+1)，t = (T - pts(i)) / (pts(i+1) - pts(i))；
     * t < 0.02 或检测到镜头切换时复制帧 i，否则交给 RIFE 插帧。输出时间戳取 T。
     */
    private suspend fun runInterpolate(
        decoder: VideoDecoder,
        encoder: VideoEncoder,
        frames: SourceFrames,
        targetFps: Float,
        denoise: Boolean,
        scene: SceneDetector,
        totalOut: Int,
        tailLimitUs: Long,
        onProgress: (Float) -> Unit
    ) {
        val bytes = frames.workW * frames.workH * 3
        val out = newFrame(bytes)
        val prevOut = if (denoise) newFrame(bytes) else null
        val scratch = PixelConvert.Scratch()
        var havePrev = false
        var lastProgress = 0f
        var produced = 0
        var k = 0

        var ptsA = frames.read(decoder, 0)
        if (ptsA < 0L) throw EnhanceException("无法解码出视频帧")
        var ptsB = frames.read(decoder, 1)
        var cutAB = false
        var newShotA = true
        var lastInterval = (1_000_000.0 / targetFps.toDouble()).toLong().coerceAtLeast(1L)

        while (ptsB >= 0L) {
            val a = frames.work(0)
            val b = frames.work(1)
            cutAB = scene.isCut(frames.src(0), frames.src(1), frames.srcW, frames.srcH)
            val span = ptsB - ptsA
            if (span > 0L) lastInterval = span
            while (true) {
                val tUs = frameTimeUs(k, targetFps)
                if (tUs >= ptsB) break
                lastProgress = beforeOutputFrame(produced, totalOut, lastProgress, onProgress)
                val t = if (tUs <= ptsA || span <= 0L) {
                    0f
                } else {
                    ((tUs - ptsA).toDouble() / span.toDouble()).toFloat()
                }
                val frame: ByteBuffer = if (t < T_EPSILON || cutAB) {
                    if (denoise) {
                        PixelConvert.copyRgb(a, out, bytes)
                        out
                    } else {
                        a
                    }
                } else {
                    if (!EnhanceNative.interpolateSafe(a, b, t, out, frames.workW, frames.workH)) {
                        throw EnhanceException("补帧推理失败：" + (EnhanceNative.lastError() ?: "未知原因"))
                    }
                    out
                }
                if (denoise) {
                    val prev = prevOut!!
                    if (!newShotA && havePrev) {
                        PixelConvert.blendRgb(frame, prev, frames.workW, frames.workH, DENOISE_WEIGHT, scratch)
                    }
                    PixelConvert.copyRgb(frame, prev, bytes)
                    havePrev = true
                }
                encoder.writeFrame(frame, tUs)
                produced++
                k++
            }
            // 推进：旧的 B 变成新的 A，再解一帧到空出来的槽位
            frames.swap()
            newShotA = cutAB
            ptsA = ptsB
            ptsB = frames.read(decoder, 1)
        }

        // 源帧用完：按最后一个间隔把末帧补足显示时长，只做复制
        val tailEnd = min(ptsA + lastInterval, tailLimitUs)
        val last = frames.work(0)
        while (true) {
            val tUs = frameTimeUs(k, targetFps)
            if (tUs >= tailEnd) break
            lastProgress = beforeOutputFrame(produced, totalOut, lastProgress, onProgress)
            val frame: ByteBuffer = if (denoise) {
                PixelConvert.copyRgb(last, out, bytes)
                out
            } else {
                last
            }
            if (denoise) {
                val prev = prevOut!!
                if (!newShotA && havePrev) {
                    PixelConvert.blendRgb(frame, prev, frames.workW, frames.workH, DENOISE_WEIGHT, scratch)
                }
                PixelConvert.copyRgb(frame, prev, bytes)
                havePrev = true
            }
            encoder.writeFrame(frame, tUs)
            produced++
            k++
        }
    }

    /** 不补帧：按源 pts 原样输出（可带超分与时域融合） */
    private suspend fun runPassthrough(
        decoder: VideoDecoder,
        encoder: VideoEncoder,
        frames: SourceFrames,
        denoise: Boolean,
        scene: SceneDetector,
        totalOut: Int,
        onProgress: (Float) -> Unit
    ) {
        val bytes = frames.workW * frames.workH * 3
        val out = if (denoise) newFrame(bytes) else null
        val prevOut = if (denoise) newFrame(bytes) else null
        val scratch = PixelConvert.Scratch()
        var havePrev = false
        var lastProgress = 0f
        var produced = 0

        var pts = frames.read(decoder, 0)
        if (pts < 0L) throw EnhanceException("无法解码出视频帧")
        var newShot = true
        while (true) {
            lastProgress = beforeOutputFrame(produced, totalOut, lastProgress, onProgress)
            var frame = frames.work(0)
            if (denoise) {
                // 上一帧被换到了槽位 1，正好用来做镜头检测
                if (produced > 0) {
                    newShot = scene.isCut(frames.src(1), frames.src(0), frames.srcW, frames.srcH)
                }
                PixelConvert.copyRgb(frame, out!!, bytes)
                frame = out
                val prev = prevOut!!
                if (!newShot && havePrev) {
                    PixelConvert.blendRgb(frame, prev, frames.workW, frames.workH, DENOISE_WEIGHT, scratch)
                }
                PixelConvert.copyRgb(frame, prev, bytes)
                havePrev = true
            }
            encoder.writeFrame(frame, pts)
            produced++
            // 交换槽位后把下一帧解进槽位 0，槽位 1 留作上一帧
            frames.swap()
            pts = frames.read(decoder, 0)
            if (pts < 0L) break
        }
    }

    // ------------------------------------------------------------------ 公共工具

    /** 每输出一帧前：取消检查、发热降速、进度上报（单调递增） */
    private suspend fun beforeOutputFrame(
        produced: Int,
        totalOut: Int,
        lastProgress: Float,
        onProgress: (Float) -> Unit
    ): Float {
        checkCancelled()
        coroutineContext.ensureActive()
        thermalGuard()
        val p = min(0.99f, produced.toFloat() / totalOut.toFloat())
        if (p > lastProgress) {
            onProgress(p)
            return p
        }
        return lastProgress
    }

    private fun checkCancelled() {
        if (cancelled) throw CancellationException("增强任务已取消")
    }

    /** 发热保护：SEVERE 时每帧降速，CRITICAL 时每 5 秒复查，最多等 60 秒 */
    private suspend fun thermalGuard() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val pm = powerManager ?: return
        var status = try {
            pm.currentThermalStatus
        } catch (_: Exception) {
            return
        }
        if (status < PowerManager.THERMAL_STATUS_SEVERE) return
        if (status < PowerManager.THERMAL_STATUS_CRITICAL) {
            delay(THERMAL_SLOW_MS)
            return
        }
        val deadline = System.currentTimeMillis() + THERMAL_WAIT_MS
        while (true) {
            delay(THERMAL_CHECK_MS)
            checkCancelled()
            status = try {
                pm.currentThermalStatus
            } catch (_: Exception) {
                return
            }
            if (status < PowerManager.THERMAL_STATUS_CRITICAL) return
            if (System.currentTimeMillis() >= deadline) {
                throw EnhanceException("设备过热，已中止")
            }
        }
    }

    /** 预览时长与结束点合并成真正的结束时间（毫秒） */
    private fun effectiveEndMs(job: EnhanceJob): Long {
        if (job.previewSeconds <= 0) return job.endMs
        val previewEnd = job.startMs + job.previewSeconds * 1000L
        return if (job.endMs > job.startMs) min(job.endMs, previewEnd) else previewEnd
    }

    private fun durationMsOf(info: SourceInfo, job: EnhanceJob, endMs: Long): Long {
        val d = if (endMs > job.startMs) endMs - job.startMs else info.durationMs - job.startMs
        return if (d > 0L) d else 0L
    }

    /** 目标码率：源码率 × 像素比 × 帧率比，夹在 1Mbps ~ 40Mbps */
    private fun targetBitrate(
        info: SourceInfo,
        srcW: Int,
        srcH: Int,
        outW: Int,
        outH: Int,
        srcFps: Float,
        outFps: Float
    ): Int {
        val base = if (info.videoBitrate > 0L) info.videoBitrate else DEFAULT_BITRATE
        val pixRatio = (outW.toDouble() * outH.toDouble()) / (srcW.toDouble() * srcH.toDouble())
        val fpsRatio = outFps.toDouble() / srcFps.toDouble()
        val raw = base.toDouble() * pixRatio * fpsRatio
        return raw.toLong().coerceIn(MIN_BITRATE, MAX_BITRATE).toInt()
    }

    /** 预计输出体积：视频按目标码率，音频按不超过 256kbps 估算，再留 1MB 余量 */
    private fun estimateBytes(info: SourceInfo, input: File, bitrate: Int, durationMs: Long): Long {
        val videoBytes = bitrate.toLong() * durationMs / 1000L / 8L
        val audioBytes = if (info.hasAudio) {
            min(input.length() / 5L, 256_000L * durationMs / 1000L)
        } else {
            0L
        }
        return videoBytes + audioBytes + (1L shl 20)
    }

    /** 剩余空间检查：预计体积超过可用空间 90% 就拒绝开始 */
    private fun checkSpace(dir: File, needBytes: Long) {
        val available = try {
            StatFs(dir.absolutePath).availableBytes
        } catch (_: Exception) {
            return
        }
        if (needBytes > 0L && available.toDouble() < needBytes.toDouble() / SPACE_RATIO) {
            throw EnhanceException(
                "存储空间不足：预计需要 " + mbText(needBytes) + "，当前可用 " + mbText(available)
            )
        }
    }

    /** 输出文件：优先用调用方指定的路径，否则按 <原名>_fps<帧率>_<倍率>x.mp4 生成 */
    private fun resolveOutput(job: EnhanceJob, outFps: Float, scale: Float): File {
        val explicit = job.output
        if (explicit != null) return explicit
        val scaleText = if (scale > 0f) numText(scale.toDouble()) + "x" else "1x"
        val name = job.input.nameWithoutExtension + "_fps" + numText(outFps.toDouble()) + "_" + scaleText
        return LocalStore.uniqueFile(LocalStore.exports(context), LocalStore.safeName(name, "mp4"))
    }

    /** 两个路径是否指向同一个文件（规范化后比较），用于防止输出覆盖输入 */
    private fun sameFile(a: File, b: File): Boolean = try {
        a.canonicalPath == b.canonicalPath
    } catch (_: IOException) {
        a.absolutePath == b.absolutePath
    }

    /** 临时文件挪到最终位置：先 rename，跨分区时退化成流拷贝 */
    private fun moveTo(temp: File, target: File) {
        target.parentFile?.mkdirs()
        if (target.exists() && !target.delete()) {
            throw EnhanceException("无法覆盖已存在的输出文件：" + target.absolutePath)
        }
        if (temp.renameTo(target)) return
        try {
            FileInputStream(temp).use { input ->
                FileOutputStream(target).use { output ->
                    input.copyTo(output, 1 shl 20)
                    output.flush()
                }
            }
        } catch (e: IOException) {
            target.delete()
            throw EnhanceException("输出文件写入失败：" + (e.message ?: "未知错误"))
        }
        temp.delete()
    }

    private companion object {
        const val FPS_TOLERANCE = 0.05f
        const val MAX_TARGET_FPS = 120f
        const val DEFAULT_FPS = 30f
        const val DEFAULT_BITRATE = 2_000_000L
        const val MIN_BITRATE = 1_000_000L
        const val MAX_BITRATE = 40_000_000L
        const val T_EPSILON = 0.02f
        const val DENOISE_WEIGHT = 0.75f
        const val THERMAL_SLOW_MS = 150L
        const val THERMAL_CHECK_MS = 5_000L
        const val THERMAL_WAIT_MS = 60_000L
        const val SPACE_RATIO = 0.9
    }
}

/** 分配一帧 RGB888 direct ByteBuffer */
private fun newFrame(bytes: Int): ByteBuffer = ByteBuffer.allocateDirect(bytes)

/** 超分输出尺寸：与原生侧一致，取 round(v * scale)，不做偶数对齐 */
private fun upDim(v: Int, scale: Float): Int = Math.round(v * scale).coerceAtLeast(1)

/** 偶数对齐（编码器要求），最小 2 */
private fun evenDim(v: Int): Int = when {
    v <= 2 -> 2
    v and 1 == 1 -> v - 1
    else -> v
}

/** 工作尺寸：超分时取超分结果并偶数对齐，否则把源尺寸偶数对齐 */
private fun workSize(w: Int, h: Int, scale: Float): Pair<Int, Int> = if (scale > 0f) {
    evenDim(upDim(w, scale)) to evenDim(upDim(h, scale))
} else {
    evenDim(w) to evenDim(h)
}

/** 第 k 个输出帧的时间戳（微秒） */
private fun frameTimeUs(k: Int, fps: Float): Long =
    Math.round(k * 1_000_000.0 / fps.toDouble()).toLong()

private fun isSupportedScale(scale: Float): Boolean =
    Math.abs(scale - 1.5f) < 0.01f || Math.abs(scale - 2.0f) < 0.01f

/** 数字转文本，最多两位小数，去掉多余的 0 */
private fun numText(v: Double): String {
    val rounded = Math.round(v * 100.0) / 100.0
    if (rounded == Math.floor(rounded)) return rounded.toLong().toString()
    var text = rounded.toString()
    while (text.endsWith("0")) text = text.substring(0, text.length - 1)
    if (text.endsWith(".")) text = text.substring(0, text.length - 1)
    return text
}

private fun mbText(bytes: Long): String = (Math.round(bytes / 1048576.0 * 10.0) / 10.0).toString() + " MB"

/**
 * 相邻两源帧的缓冲池：解码缓冲（转正后的原生尺寸）、超分缓冲、工作尺寸缓冲。
 * 超分缓冲的宽高严格等于原生侧的 round(w*scale)，工作尺寸与上一步一致时直接复用不额外分配。
 * 槽位 0 / 1 可以整体交换，swap() 之后旧帧变成"上一帧"，空出来的槽位给新帧。
 */
private class SourceFrames(
    val srcW: Int,
    val srcH: Int,
    val workW: Int,
    val workH: Int,
    private val scale: Float,
    private val scratch: PixelConvert.Scratch
) {
    private val srcBytes = srcW * srcH * 3
    private val upW = if (scale > 0f) upDim(srcW, scale) else 0
    private val upH = if (scale > 0f) upDim(srcH, scale) else 0
    private val upBytes = upW * upH * 3
    private val workBytes = workW * workH * 3

    private val srcBufs = arrayOf(newFrame(srcBytes), newFrame(srcBytes))
    private val upBufs: Array<ByteBuffer>? =
        if (scale > 0f) arrayOf(newFrame(upBytes), newFrame(upBytes)) else null
    private val workBufs: Array<ByteBuffer>? = when {
        scale > 0f && upW == workW && upH == workH -> null
        scale <= 0f && srcW == workW && srcH == workH -> null
        else -> arrayOf(newFrame(workBytes), newFrame(workBytes))
    }

    /** 槽位里的解码帧（转正后的原生尺寸），用于镜头检测 */
    fun src(slot: Int): ByteBuffer = srcBufs[slot]

    /** 槽位里工作尺寸的帧，交给推理 / 编码 */
    fun work(slot: Int): ByteBuffer = workBufs?.get(slot) ?: (upBufs?.get(slot) ?: srcBufs[slot])

    /** 解码下一帧到指定槽位并转成工作尺寸；没有更多帧返回 -1 */
    fun read(decoder: VideoDecoder, slot: Int): Long {
        val pts = decoder.readFrame(srcBufs[slot])
        if (pts < 0L) return pts
        convert(slot)
        return pts
    }

    private fun convert(slot: Int) {
        val upArr = upBufs
        if (upArr != null) {
            if (!EnhanceNative.upscaleSafe(srcBufs[slot], srcW, srcH, scale, upArr[slot])) {
                throw EnhanceException("超分推理失败：" + (EnhanceNative.lastError() ?: "未知原因"))
            }
            val workArr = workBufs
            if (workArr != null) {
                PixelConvert.scaleRgb(upArr[slot], upW, upH, workArr[slot], workW, workH, scratch)
            }
        } else {
            val workArr = workBufs
            if (workArr != null) {
                PixelConvert.scaleRgb(srcBufs[slot], srcW, srcH, workArr[slot], workW, workH, scratch)
            }
        }
    }

    /** 交换两个槽位 */
    fun swap() {
        val s = srcBufs[0]
        srcBufs[0] = srcBufs[1]
        srcBufs[1] = s
        val upArr = upBufs
        if (upArr != null) {
            val u = upArr[0]
            upArr[0] = upArr[1]
            upArr[1] = u
        }
        val workArr = workBufs
        if (workArr != null) {
            val w = workArr[0]
            workArr[0] = workArr[1]
            workArr[1] = w
        }
    }
}
