package com.saki.videocut.enhance

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaCodecList
import android.media.MediaMuxer
import android.os.Build
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer

/**
 * 视频编码器：MediaCodec(H.264) + MediaMuxer。
 *
 * 接收 RGB888 帧（direct ByteBuffer，width * height * 3 字节）与时间戳（微秒），
 * 内部转成 NV12 喂给编码器；音轨用 MediaExtractor 从 audioStartMs 起原样拷贝，
 * 时间戳同样减去起始时间，保证音画对齐。
 *
 * 用法：writeFrame(...) 循环 -> finish() -> close()（close 可重复调用）。
 * 中途放弃时直接 close()，输出文件不完整，由调用方删除。
 */
class VideoEncoder(
    private val output: File,
    private val width: Int,
    private val height: Int,
    fps: Float,
    bitrate: Int,
    private val matrix: Int,
    private val audioSource: File? = null,
    private val audioStartMs: Long = 0L,
    private val audioEndMs: Long = -1L
) : Closeable {

    private val codec: MediaCodec
    private val muxer: MediaMuxer
    private val info = MediaCodec.BufferInfo()
    private val audioInfo = MediaCodec.BufferInfo()
    private val scratch = PixelConvert.Scratch()

    private var audioExtractor: MediaExtractor? = null
    private var audioBuffer: ByteBuffer? = null
    private var audioTrack = -1
    private var audioDone = true
    private var audioStartUs = 0L
    private var audioEndUs = Long.MAX_VALUE

    private var videoTrack = -1
    private var muxerStarted = false
    private var muxerStopped = false
    private var stride = width
    private var sliceHeight = height
    private var layoutKnown = false
    private var skipProbeOutput = false
    private var frameIntervalUs = 33_333L
    private var lastPtsUs = 0L
    private var eosSeen = false
    private var released = false

    init {
        if (width <= 0 || height <= 0 || (width and 1) != 0 || (height and 1) != 0) {
            throw EnhanceException("输出尺寸必须是正偶数：" + width + "x" + height)
        }
        frameIntervalUs = (1_000_000.0 / fps.coerceAtLeast(1f)).toLong().coerceAtLeast(1L)
        output.parentFile?.mkdirs()

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
        format.setInteger(
            MediaFormat.KEY_COLOR_FORMAT,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
        )
        // 显式写色彩元数据，取值与 rgbToNv12 的实际输出保持一致：
        // 矩阵取自解码时的 matrix 判定，YUV 一律限幅，传递特性是 SDR。
        // 不写的话播放器会按自己的默认（例如按分辨率猜 BT.709 / 全幅）解读，颜色会偏。
        val color = VideoColor.metadataFor(matrix)
        format.setInteger(MediaFormat.KEY_COLOR_STANDARD, color.standard)
        format.setInteger(MediaFormat.KEY_COLOR_RANGE, color.range)
        format.setInteger(MediaFormat.KEY_COLOR_TRANSFER, color.transfer)
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate.coerceAtLeast(100_000))
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        format.setInteger(MediaFormat.KEY_FRAME_RATE, Math.round(fps).coerceAtLeast(1))

        // 硬件编码器在高分辨率 / 高码率下 configure 很容易抛 CodecException / IllegalArgumentException，
        // 这里按「硬件优先、软件 avc 兜底」逐个尝试，全部失败才报中文错误，避免直接崩。
        var chosen: MediaCodec? = null
        var lastError: Throwable? = null
        for (name in candidateEncoderNames()) {
            val c = try {
                if (name == null) {
                    MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                } else {
                    MediaCodec.createByCodecName(name)
                }
            } catch (t: Throwable) {
                lastError = t
                continue
            }
            try {
                c.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                c.start()
                chosen = c
                break
            } catch (t: Throwable) {
                lastError = t
                try {
                    c.release()
                } catch (_: Throwable) {
                }
            }
        }
        codec = chosen ?: throw EnhanceException(
            "编码器初始化失败：" + (lastError?.message ?: "找不到可用的 H.264 编码器")
        )

        muxer = try {
            MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        } catch (e: Exception) {
            try {
                codec.stop()
            } catch (_: Exception) {
            }
            try {
                codec.release()
            } catch (_: Exception) {
            }
            throw EnhanceException("无法创建输出文件：" + (e.message ?: "未知错误"))
        }

        try {
            readLayout(codec.inputFormat)
            setupAudio()
        } catch (t: Throwable) {
            // 构造器抛出时对象还没交付给调用方，close() 永远不会被调用：这里必须自己收尾，
            // 否则 MediaCodec / MediaMuxer（已打开输出文件句柄）/ 音频 MediaExtractor 会泄漏到进程结束。
            try {
                audioExtractor?.release()
            } catch (_: Throwable) {
            }
            try {
                muxer.release()
            } catch (_: Throwable) {
            }
            try {
                codec.stop()
            } catch (_: Throwable) {
            }
            try {
                codec.release()
            } catch (_: Throwable) {
            }
            throw t
        }
    }

    /**
     * 候选编码器名单：先支持 NV12 的，再其它；同桶里硬件在前、软件（OMX.google / c2.android）在后。
     * 名单为空时返回 [null]，退化成系统的 createEncoderByType 默认挑选。
     */
    private fun candidateEncoderNames(): List<String?> {
        val preferred = ArrayList<String>()
        val fallback = ArrayList<String>()
        try {
            val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            for (info in infos) {
                if (!info.isEncoder) continue
                val supportsAvc = try {
                    info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) }
                } catch (_: Throwable) {
                    false
                }
                if (!supportsAvc) continue
                val software = try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        info.isSoftwareOnly
                    } else {
                        info.name.startsWith("OMX.google.") || info.name.startsWith("c2.android.")
                    }
                } catch (_: Throwable) {
                    false
                }
                val supportsNv12 = try {
                    val caps = info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                    caps.colorFormats.any {
                        it == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
                    }
                } catch (_: Throwable) {
                    false
                }
                val bucket = if (supportsNv12) preferred else fallback
                if (software) bucket.add(info.name) else bucket.add(0, info.name)
            }
        } catch (_: Throwable) {
        }
        val out = ArrayList<String?>(preferred.size + fallback.size + 1)
        out.addAll(preferred)
        out.addAll(fallback)
        if (out.isEmpty()) out.add(null)
        return out
    }

    /** 写入一帧；ptsUs 为相对起始时间的时间戳（微秒） */
    fun writeFrame(rgb: ByteBuffer, ptsUs: Long) {
        if (released) throw EnhanceException("编码器已释放")
        try {
            writeFrameInternal(rgb, ptsUs)
        } catch (e: EnhanceException) {
            throw e
        } catch (t: Throwable) {
            // MediaCodec 的 IllegalStateException / CodecException / IllegalArgumentException 统一转中文
            throw EnhanceException("编码写入失败：" + (t.message ?: t.javaClass.simpleName))
        }
    }

    private fun writeFrameInternal(rgb: ByteBuffer, ptsUs: Long) {
        prepareLayout()
        writeAudioUpTo(ptsUs)

        var index = codec.dequeueInputBuffer(TIMEOUT_US)
        var waits = 0
        while (index < 0) {
            drain(false)
            index = codec.dequeueInputBuffer(TIMEOUT_US)
            waits++
            if (waits > MAX_IDLE_POLLS) throw EnhanceException("编码器输入缓冲区长时间不可用")
        }
        val input = codec.getInputBuffer(index)
            ?: throw EnhanceException("编码器输入缓冲区为空")
        PixelConvert.rgbToNv12(rgb, width, height, input, stride, sliceHeight, matrix, scratch)
        val bytes = stride * sliceHeight + stride * ((height + 1) / 2)
        codec.queueInputBuffer(index, 0, bytes, ptsUs, 0)
        if (ptsUs > lastPtsUs) lastPtsUs = ptsUs
        drain(false)
    }

    /** 送入结束标志并收尾；调用后文件才是完整的 MP4 */
    fun finish() {
        if (released) return
        released = true
        try {
            finishInternal()
        } catch (e: EnhanceException) {
            throw e
        } catch (t: Throwable) {
            throw EnhanceException("编码收尾失败：" + (t.message ?: t.javaClass.simpleName))
        }
    }

    private fun finishInternal() {
        try {
            if (!muxerStarted) throw EnhanceException("没有编码任何帧，输出无效")
            writeAudioUpTo(Long.MAX_VALUE)

            var index = codec.dequeueInputBuffer(TIMEOUT_US)
            var waits = 0
            while (index < 0) {
                drain(false)
                index = codec.dequeueInputBuffer(TIMEOUT_US)
                waits++
                if (waits > MAX_IDLE_POLLS) throw EnhanceException("编码器输入缓冲区长时间不可用")
            }
            codec.queueInputBuffer(
                index, 0, 0, lastPtsUs + frameIntervalUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM
            )
            drain(true)
            if (!eosSeen) throw EnhanceException("编码器没有输出结束标志")
            try {
                muxer.stop()
                muxerStopped = true
            } catch (e: Exception) {
                throw EnhanceException("封装器收尾失败：" + (e.message ?: "未知错误"))
            }
        } finally {
            releaseAll()
        }
    }

    /** 释放全部资源；未 finish() 时输出文件不完整 */
    override fun close() {
        if (released) return
        released = true
        releaseAll()
    }

    private fun releaseAll() {
        if (muxerStarted && !muxerStopped) {
            try {
                muxer.stop()
            } catch (_: Exception) {
            }
            muxerStopped = true
        }
        try {
            muxer.release()
        } catch (_: Exception) {
        }
        try {
            codec.stop()
        } catch (_: Exception) {
        }
        try {
            codec.release()
        } catch (_: Exception) {
        }
        val extractor = audioExtractor
        audioExtractor = null
        if (extractor != null) {
            try {
                extractor.release()
            } catch (_: Exception) {
            }
        }
    }

    /** 从格式里读 stride / slice-height；读不到或不合理时保持宽高 */
    private fun readLayout(format: MediaFormat) {
        val s = try {
            if (format.containsKey(MediaFormat.KEY_STRIDE)) format.getInteger(MediaFormat.KEY_STRIDE) else 0
        } catch (_: Exception) {
            0
        }
        val sh = try {
            if (format.containsKey(MediaFormat.KEY_SLICE_HEIGHT)) {
                format.getInteger(MediaFormat.KEY_SLICE_HEIGHT)
            } else {
                0
            }
        } catch (_: Exception) {
            0
        }
        if (s >= width && sh >= height) {
            stride = s
            sliceHeight = sh
            layoutKnown = true
        }
    }

    /**
     * 输入格式没有给出 stride / slice-height 时，先插一帧探测帧，
     * 从编码器的输出格式里读出真实布局，避免整段画面错位。
     */
    private fun prepareLayout() {
        if (layoutKnown) return
        layoutKnown = true
        val index = codec.dequeueInputBuffer(TIMEOUT_US)
        if (index < 0) return
        val input = codec.getInputBuffer(index) ?: return
        val capacity = input.capacity()
        val tight = width.toLong() * height.toLong() * 3L / 2L
        if (capacity.toLong() <= tight) {
            // 缓冲正好是紧凑布局，按宽高排列即可
            return
        }
        for (i in 0 until capacity) input.put(i, 16.toByte())
        codec.queueInputBuffer(index, 0, capacity, 0L, 0)
        skipProbeOutput = true
        var polls = 0
        while (polls < MAX_PROBE_POLLS) {
            val out = codec.dequeueOutputBuffer(info, TIMEOUT_US)
            when {
                out == MediaCodec.INFO_TRY_AGAIN_LATER -> polls++
                out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    readLayout(codec.outputFormat)
                    startMuxer(codec.outputFormat)
                    return
                }
                out >= 0 -> {
                    polls = 0
                    // 探测帧的编码结果直接丢弃
                    codec.releaseOutputBuffer(out, false)
                    // 探测帧已经吐出来了：标志必须清掉，否则 drain() 会把第一帧真实输出也当成探测帧吞掉
                    skipProbeOutput = false
                }
                else -> polls = 0
            }
        }
    }

    private fun startMuxer(format: MediaFormat) {
        if (muxerStarted) throw EnhanceException("编码器输出格式重复变化")
        videoTrack = try {
            muxer.addTrack(format)
        } catch (e: Exception) {
            throw EnhanceException("视频轨格式无法写入 MP4：" + (e.message ?: "未知错误"))
        }
        try {
            muxer.start()
        } catch (e: Exception) {
            throw EnhanceException("封装器启动失败：" + (e.message ?: "未知错误"))
        }
        muxerStarted = true
    }

    /** 排空编码器输出；waitForEnd 为 true 时一直等到结束标志 */
    private fun drain(waitForEnd: Boolean) {
        var waits = 0
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (waitForEnd) TIMEOUT_US else 0L)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!waitForEnd) return
                    waits++
                    if (waits > MAX_IDLE_POLLS) throw EnhanceException("编码器长时间没有输出结束标志")
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    waits = 0
                    startMuxer(codec.outputFormat)
                }
                index >= 0 -> {
                    waits = 0
                    val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    val isEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    try {
                        if (!isConfig && info.size > 0) {
                            if (skipProbeOutput) {
                                // 布局探测帧的输出不进文件
                                skipProbeOutput = false
                            } else {
                                if (!muxerStarted) throw EnhanceException("编码器输出早于格式变化")
                                val buffer = codec.getOutputBuffer(index)
                                    ?: throw EnhanceException("编码器输出缓冲区为空")
                                muxer.writeSampleData(videoTrack, buffer, info)
                            }
                        }
                    } finally {
                        codec.releaseOutputBuffer(index, false)
                    }
                    if (isEos) {
                        eosSeen = true
                        return
                    }
                }
                else -> waits = 0 // INFO_OUTPUT_BUFFERS_CHANGED，忽略
            }
        }
    }

    /** 准备音轨：选中音频轨、登记到 muxer（必须在 muxer.start() 之前） */
    private fun setupAudio() {
        val source = audioSource ?: return
        if (!source.isFile) return
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(source.absolutePath)
            val track = VideoDecoder.findAudioTrack(extractor)
            if (track < 0) {
                extractor.release()
                return
            }
            val format = extractor.getTrackFormat(track)
            audioTrack = try {
                muxer.addTrack(format)
            } catch (e: Exception) {
                extractor.release()
                throw EnhanceException("音轨格式无法写入 MP4：" + (e.message ?: "未知错误"))
            }
            extractor.selectTrack(track)
            audioStartUs = audioStartMs.coerceAtLeast(0L) * 1000L
            audioEndUs = if (audioEndMs > audioStartMs) audioEndMs * 1000L else Long.MAX_VALUE
            if (audioStartUs > 0L) {
                extractor.seekTo(audioStartUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }
            val maxInput = try {
                if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                    format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                } else {
                    0
                }
            } catch (_: Exception) {
                0
            }
            audioBuffer = ByteBuffer.allocateDirect(maxOf(maxInput, 1 shl 20))
            audioDone = false
            audioExtractor = extractor
        } catch (e: EnhanceException) {
            throw e
        } catch (e: Exception) {
            try {
                extractor.release()
            } catch (_: Exception) {
            }
            throw EnhanceException("音轨初始化失败：" + (e.message ?: "未知错误"))
        }
    }

    /** 把时间戳不超过 limitUs 的音频样本写进 muxer */
    private fun writeAudioUpTo(limitUs: Long) {
        if (audioDone || !muxerStarted) return
        val extractor = audioExtractor ?: run {
            audioDone = true
            return
        }
        val buffer = audioBuffer ?: run {
            audioDone = true
            return
        }
        while (true) {
            val sampleTime = extractor.sampleTime
            if (sampleTime < 0L || sampleTime >= audioEndUs) {
                audioDone = true
                return
            }
            if (sampleTime >= audioStartUs) {
                val rel = sampleTime - audioStartUs
                if (rel > limitUs) return
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) {
                    audioDone = true
                    return
                }
                val flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                    MediaCodec.BUFFER_FLAG_KEY_FRAME
                } else {
                    0
                }
                audioInfo.set(0, size, rel, flags)
                muxer.writeSampleData(audioTrack, buffer, audioInfo)
            }
            if (!extractor.advance()) {
                audioDone = true
                return
            }
        }
    }

    companion object {
        private const val TIMEOUT_US = 10_000L
        private const val MAX_IDLE_POLLS = 1000
        private const val MAX_PROBE_POLLS = 200
    }
}
