package com.saki.videocut.enhance

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/**
 * 视频解码器：MediaExtractor + MediaCodec。
 *
 * 输出为转正后的 RGB888 direct ByteBuffer（行优先，outWidth * outHeight * 3 字节），
 * 时间戳统一减去起始时间（相对 startMs 归零）。
 *
 * 用法：start() -> 循环 readFrame(dst) 直到返回 -1 -> close()。
 * 内部缓冲全部复用，readFrame 不分配新缓冲（Scratch 数组除外）。
 */
class VideoDecoder(
    private val input: File,
    private val startMs: Long = 0L,
    private val endMs: Long = -1L
) : Closeable {

    private val extractor = MediaExtractor()
    private val info = MediaCodec.BufferInfo()
    private val scratch = PixelConvert.Scratch()
    private var codec: MediaCodec? = null

    /** 轨道声明的编码宽高（未转正） */
    var width = 0
        private set
    var height = 0
        private set

    /** 容器旋转角度（0 / 90 / 180 / 270） */
    var rotation = 0
        private set

    /** 色彩矩阵（PixelConvert.MATRIX_BT601 / MATRIX_BT709） */
    var matrix = PixelConvert.MATRIX_BT709
        private set

    /** 轨道是否声明为全幅（0..255）；未声明一律按限幅处理 */
    var fullRange = false
        private set

    /** 转正后的宽高，rotation 为 90 / 270 时宽高互换 */
    var outWidth = 0
        private set
    var outHeight = 0
        private set

    /** 一帧 RGB888 的字节数 */
    val frameBytes: Int get() = outWidth * outHeight * 3

    private var startUs = 0L
    private var endUs = Long.MAX_VALUE
    private var limitUs = Long.MAX_VALUE
    private var inputDone = false
    private var outputDone = false
    private var idlePolls = 0
    private var started = false

    /** 打开文件、选中视频轨并启动解码器 */
    fun start() {
        if (started) return
        if (!input.isFile) throw EnhanceException("输入文件不存在：" + input.absolutePath)
        try {
            extractor.setDataSource(input.absolutePath)
        } catch (e: IOException) {
            throw EnhanceException("无法打开视频文件：" + (e.message ?: "未知错误"))
        } catch (e: Exception) {
            throw EnhanceException("视频文件无法解析：" + (e.message ?: "未知错误"))
        }
        val track = findVideoTrack(extractor)
        if (track < 0) throw EnhanceException("文件中没有视频轨")
        val format = extractor.getTrackFormat(track)
        width = intOf(format, MediaFormat.KEY_WIDTH)
            ?: throw EnhanceException("视频轨缺少宽度信息")
        height = intOf(format, MediaFormat.KEY_HEIGHT)
            ?: throw EnhanceException("视频轨缺少高度信息")
        if (width <= 0 || height <= 0) throw EnhanceException("视频尺寸异常：" + width + "x" + height)
        rotation = rotationOf(format)
        val colorStandard = intOf(format, MediaFormat.KEY_COLOR_STANDARD) ?: 0
        matrix = PixelConvert.matrixFor(height, colorStandard)
        // 轨道声明全幅（0..255）时才按全幅转换，未声明一律按限幅处理
        fullRange = VideoColor.isFullRange(intOf(format, MediaFormat.KEY_COLOR_RANGE))
        val mime = format.getString(MediaFormat.KEY_MIME)
            ?: throw EnhanceException("视频轨缺少 MIME 类型")
        // 补帧页的 probe 已经拦过 HDR / 10-bit，这里再兜一次：
        // benchmark / run 路径会直接 new VideoDecoder，不经过 probe。
        val verdict = VideoColor.inspect(
            mime,
            intOf(format, MediaFormat.KEY_COLOR_STANDARD),
            intOf(format, MediaFormat.KEY_COLOR_TRANSFER),
            intOf(format, MediaFormat.KEY_PROFILE)
        )
        if (verdict.rejected) throw EnhanceException(verdict.reason)
        outWidth = PixelConvert.rotatedWidth(width, height, rotation)
        outHeight = PixelConvert.rotatedHeight(width, height, rotation)

        startUs = startMs.coerceAtLeast(0L) * 1000L
        endUs = if (endMs > startMs) endMs * 1000L else Long.MAX_VALUE
        limitUs = if (endMs > startMs) (endMs - startMs) * 1000L else Long.MAX_VALUE

        extractor.selectTrack(track)
        if (startUs > 0L) {
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        }

        val decoder = try {
            MediaCodec.createDecoderByType(mime)
        } catch (e: Exception) {
            throw EnhanceException("找不到可用的解码器：" + mime)
        }
        try {
            decoder.configure(format, null, null, 0)
            decoder.start()
        } catch (e: Exception) {
            try {
                decoder.release()
            } catch (_: Exception) {
            }
            throw EnhanceException("解码器初始化失败：" + (e.message ?: "未知错误"))
        }
        codec = decoder
        started = true
    }

    /**
     * 解码下一帧并写入 dst（容量至少 frameBytes）。
     * @return 相对 startMs 的时间戳（微秒）；没有更多帧时返回 -1
     */
    fun readFrame(dst: ByteBuffer): Long {
        if (!started) throw EnhanceException("解码器尚未启动")
        if (this.codec == null) throw EnhanceException("解码器已关闭")
        if (outputDone) return -1L
        if (dst.capacity() < frameBytes) {
            throw EnhanceException(
                "帧缓冲区容量不足：需要 " + frameBytes + " 字节，实际 " + dst.capacity() + " 字节"
            )
        }
        try {
            return readFrameInternal(dst)
        } catch (e: EnhanceException) {
            throw e
        } catch (t: Throwable) {
            // MediaCodec 的 IllegalStateException / CodecException / IllegalArgumentException 统一转中文
            throw EnhanceException("解码失败：" + (t.message ?: t.javaClass.simpleName))
        }
    }

    private fun readFrameInternal(dst: ByteBuffer): Long {
        val codec = this.codec ?: throw EnhanceException("解码器已关闭")
        while (true) {
            feedInput(codec)
            val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    idlePolls++
                    if (idlePolls > MAX_IDLE_POLLS) {
                        throw EnhanceException("解码器长时间没有输出，已中止")
                    }
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    idlePolls = 0
                    // 个别设备的实际输出尺寸与轨道声明不一致，按输出格式重新换算
                    val format = codec.outputFormat
                    // 输出格式可能补上轨道里没有的量程声明，缺键则沿用轨道值
                    intOf(format, MediaFormat.KEY_COLOR_RANGE)?.let {
                        fullRange = VideoColor.isFullRange(it)
                    }
                    val w = intOf(format, MediaFormat.KEY_WIDTH) ?: width
                    val h = intOf(format, MediaFormat.KEY_HEIGHT) ?: height
                    if (w > 0 && h > 0 && (w != width || h != height)) {
                        width = w
                        height = h
                        outWidth = PixelConvert.rotatedWidth(w, h, rotation)
                        outHeight = PixelConvert.rotatedHeight(w, h, rotation)
                        if (dst.capacity() < frameBytes) {
                            throw EnhanceException("解码尺寸变化后帧缓冲区容量不足")
                        }
                    }
                }
                index >= 0 -> {
                    idlePolls = 0
                    val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    val pts = info.presentationTimeUs - startUs
                    try {
                        if (pts < 0L || pts >= limitUs) {
                            // 起始点之前（seek 回退的关键帧）或结束点之后的帧直接丢弃
                            if (eos) {
                                outputDone = true
                                return -1L
                            }
                            continue
                        }
                        val image = codec.getOutputImage(index)
                            ?: throw EnhanceException("解码器没有返回图像数据")
                        try {
                            PixelConvert.yuv420ToRgb(
                                image, dst, outWidth, outHeight, rotation, matrix, fullRange, scratch
                            )
                        } finally {
                            image.close()
                        }
                        if (eos) outputDone = true
                        return pts
                    } finally {
                        codec.releaseOutputBuffer(index, false)
                    }
                }
                else -> idlePolls = 0 // INFO_OUTPUT_BUFFERS_CHANGED，忽略
            }
        }
    }

    /** 喂入一个压缩样本；读到结尾或越过结束点时补一个 EOS 标志 */
    private fun feedInput(codec: MediaCodec) {
        if (inputDone) return
        try {
            feedInputInternal(codec)
        } catch (e: EnhanceException) {
            throw e
        } catch (t: Throwable) {
            throw EnhanceException("解码输入失败：" + (t.message ?: t.javaClass.simpleName))
        }
    }

    private fun feedInputInternal(codec: MediaCodec) {
        val index = codec.dequeueInputBuffer(TIMEOUT_US)
        if (index < 0) return
        val buffer = codec.getInputBuffer(index)
            ?: throw EnhanceException("解码器输入缓冲区为空")
        buffer.clear()
        val size = extractor.readSampleData(buffer, 0)
        val sampleTime = extractor.sampleTime
        if (size < 0 || sampleTime >= endUs) {
            codec.queueInputBuffer(index, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            inputDone = true
            return
        }
        codec.queueInputBuffer(index, 0, size, sampleTime, 0)
        extractor.advance()
    }

    /** 释放解码器与 extractor，可重复调用 */
    override fun close() {
        val decoder = codec
        codec = null
        if (decoder != null) {
            try {
                decoder.stop()
            } catch (_: Exception) {
            }
            try {
                decoder.release()
            } catch (_: Exception) {
            }
        }
        try {
            extractor.release()
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val TIMEOUT_US = 10_000L
        private const val MAX_IDLE_POLLS = 500
        private const val PROBE_SAMPLES = 300
        private const val VFR_RATIO = 0.25
        private const val VFR_SHARE = 0.20

        /** 找视频轨下标，没有返回 -1 */
        fun findVideoTrack(extractor: MediaExtractor): Int {
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) return i
            }
            return -1
        }

        /** 找音频轨下标，没有返回 -1 */
        fun findAudioTrack(extractor: MediaExtractor): Int {
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) return i
            }
            return -1
        }

        /** 探测视频信息：尺寸、旋转、帧率（实测与标称）、是否可变帧率、时长、码率、音轨、解码器名 */
        fun probe(input: File): SourceInfo {
            if (!input.isFile) throw EnhanceException("输入文件不存在：" + input.absolutePath)
            val extractor = MediaExtractor()
            try {
                try {
                    extractor.setDataSource(input.absolutePath)
                } catch (e: IOException) {
                    throw EnhanceException("无法打开视频文件：" + (e.message ?: "未知错误"))
                } catch (e: Exception) {
                    throw EnhanceException("视频文件无法解析：" + (e.message ?: "未知错误"))
                }
                val trackCount = extractor.trackCount
                val videoTrack = findVideoTrack(extractor)
                if (videoTrack < 0) throw EnhanceException("文件中没有视频轨")
                var hasAudio = false
                for (i in 0 until trackCount) {
                    val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("audio/")) {
                        hasAudio = true
                        break
                    }
                }
                val format = extractor.getTrackFormat(videoTrack)
                val width = intOf(format, MediaFormat.KEY_WIDTH)
                    ?: throw EnhanceException("视频轨缺少宽度信息")
                val height = intOf(format, MediaFormat.KEY_HEIGHT)
                    ?: throw EnhanceException("视频轨缺少高度信息")
                val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
                // HDR / 10-bit 在这里拒绝：补帧页「读取视频信息」阶段就会给出提示原文
                val verdict = VideoColor.inspect(
                    mime,
                    intOf(format, MediaFormat.KEY_COLOR_STANDARD),
                    intOf(format, MediaFormat.KEY_COLOR_TRANSFER),
                    intOf(format, MediaFormat.KEY_PROFILE)
                )
                if (verdict.rejected) throw EnhanceException(verdict.reason)
                val nominal = frameRateOf(format)
                val bitrate = longOf(format, MediaFormat.KEY_BIT_RATE) ?: 0L
                val durationUs = longOf(format, MediaFormat.KEY_DURATION) ?: 0L

                // 顺序读前 300 个样本时间戳，实测平均帧率与间隔抖动
                extractor.selectTrack(videoTrack)
                val stamps = LongArray(PROBE_SAMPLES)
                var n = 0
                while (n < PROBE_SAMPLES) {
                    val t = extractor.sampleTime
                    if (t < 0L) break
                    stamps[n] = t
                    n++
                    if (!extractor.advance()) break
                }
                var fps = 0f
                var isVfr = false
                if (n >= 2) {
                    val span = (stamps[n - 1] - stamps[0]).toDouble()
                    if (span > 0.0) {
                        fps = ((n - 1) * 1_000_000.0 / span).toFloat()
                        val avg = span / (n - 1)
                        var jitter = 0
                        for (i in 0 until n - 1) {
                            val d = (stamps[i + 1] - stamps[i]).toDouble()
                            if (Math.abs(d - avg) / avg > VFR_RATIO) jitter++
                        }
                        isVfr = jitter.toDouble() / (n - 1).toDouble() > VFR_SHARE
                    }
                }
                if (fps > 1000f) fps = 1000f
                return SourceInfo(
                    width = width,
                    height = height,
                    rotation = rotationOf(format),
                    fps = fps,
                    nominalFps = if (nominal > 0f) nominal else fps,
                    isVfr = isVfr,
                    durationMs = if (durationUs > 0L) durationUs / 1000L else 0L,
                    videoBitrate = if (bitrate > 0L) bitrate else 0L,
                    hasAudio = hasAudio,
                    codecName = decoderNameFor(format, mime),
                    sampleCount = n
                )
            } finally {
                try {
                    extractor.release()
                } catch (_: Exception) {
                }
            }
        }

        private fun intOf(format: MediaFormat, key: String): Int? {
            if (!format.containsKey(key)) return null
            return try {
                format.getInteger(key)
            } catch (_: Exception) {
                null
            }
        }

        private fun longOf(format: MediaFormat, key: String): Long? {
            if (!format.containsKey(key)) return null
            return try {
                format.getLong(key)
            } catch (_: Exception) {
                null
            }
        }

        private fun frameRateOf(format: MediaFormat): Float {
            if (!format.containsKey(MediaFormat.KEY_FRAME_RATE)) return 0f
            val intRate = try {
                format.getInteger(MediaFormat.KEY_FRAME_RATE)
            } catch (_: Exception) {
                null
            }
            if (intRate != null && intRate > 0) return intRate.toFloat()
            return try {
                val f = format.getFloat(MediaFormat.KEY_FRAME_RATE)
                if (f > 0f) f else 0f
            } catch (_: Exception) {
                0f
            }
        }

        private fun rotationOf(format: MediaFormat): Int {
            val raw = intOf(format, KEY_ROTATION) ?: 0
            val normalized = ((raw % 360) + 360) % 360
            return if (normalized == 90 || normalized == 180 || normalized == 270) normalized else 0
        }

        private fun decoderNameFor(format: MediaFormat, mime: String): String {
            return try {
                MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format) ?: mime
            } catch (_: Exception) {
                mime
            }
        }

        /** 容器旋转角度的键名（用字符串常量，避免 KEY_ROTATION 在新版本上的命名差异） */
        private const val KEY_ROTATION = "rotation-degrees"
    }
}
