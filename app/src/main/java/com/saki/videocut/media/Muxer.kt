package com.saki.videocut.media

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import kotlin.coroutines.coroutineContext

/**
 * 不重编码的封装工具，只用平台 MediaExtractor / MediaMuxer。
 */
private fun sampleFlags(extractor: MediaExtractor): Int =
    if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
        MediaCodec.BUFFER_FLAG_KEY_FRAME
    } else {
        0
    }

object Muxer {

    private const val BUFFER_SIZE = 1024 * 1024
    private const val VIDEO_MIME_PREFIX = "video/"
    private const val AUDIO_MIME_PREFIX = "audio/"

    /**
     * 把 DASH 的视频轨（无音轨 m4s）+ 音频轨（m4s）封装进同一个 MP4，不重编码，按时间戳交错写入。
     */
    suspend fun mergeVideoAudio(video: File, audio: File, out: File, onProgress: (Float) -> Unit = {}) {
        withContext(Dispatchers.IO) {
            requireReadable(video, "视频轨文件")
            requireReadable(audio, "音频轨文件")
            prepareOutput(out)

            var videoExtractor: MediaExtractor? = null
            var audioExtractor: MediaExtractor? = null
            var muxer: MediaMuxer? = null
            var muxerStarted = false
            try {
                val videoSource = openExtractor(video)
                videoExtractor = videoSource
                val audioSource = openExtractor(audio)
                audioExtractor = audioSource

                val videoTrack = findTrack(videoSource, VIDEO_MIME_PREFIX)
                    ?: throw IllegalStateException("视频文件里没有找到视频轨：${video.name}")
                val audioTrack = findTrack(audioSource, AUDIO_MIME_PREFIX)
                    ?: throw IllegalStateException("音频文件里没有找到音频轨：${audio.name}")

                val videoFormat = videoSource.getTrackFormat(videoTrack)
                val audioFormat = audioSource.getTrackFormat(audioTrack)
                videoSource.selectTrack(videoTrack)
                audioSource.selectTrack(audioTrack)

                val muxerLocal = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                muxer = muxerLocal
                val videoOutIndex = muxerLocal.addTrack(videoFormat)
                val audioOutIndex = muxerLocal.addTrack(audioFormat)
                muxerLocal.start()
                muxerStarted = true

                val videoReader = TrackReader(videoSource, videoOutIndex, bufferSizeFor(videoFormat))
                val audioReader = TrackReader(audioSource, audioOutIndex, bufferSizeFor(audioFormat))
                videoReader.seekToStart()
                audioReader.seekToStart()
                videoReader.load()
                audioReader.load()

                val totalVideoBytes = video.length().coerceAtLeast(1L)
                val info = MediaCodec.BufferInfo()
                while (videoReader.hasSample || audioReader.hasSample) {
                    coroutineContext.ensureActive()
                    val pickVideo = !audioReader.hasSample ||
                        (videoReader.hasSample && videoReader.timeUs <= audioReader.timeUs)
                    val reader = if (pickVideo) videoReader else audioReader
                    reader.writeTo(muxerLocal, info)
                    reader.advanceAndLoad()
                    if (pickVideo) {
                        onProgress((videoReader.bytesWritten.toFloat() / totalVideoBytes).coerceIn(0f, 1f))
                    }
                }

                if (videoReader.samplesWritten == 0L && audioReader.samplesWritten == 0L) {
                    throw IllegalStateException("没有读到任何可写入的样本：${video.name} / ${audio.name}")
                }
                muxerLocal.stop()
                muxerStarted = false
                onProgress(1f)
            } catch (e: CancellationException) {
                runCatching { if (muxerStarted) muxer?.stop() }
                runCatching { out.delete() }
                throw e
            } catch (e: Exception) {
                runCatching { if (muxerStarted) muxer?.stop() }
                runCatching { out.delete() }
                throw IllegalStateException("合并音视频失败：${e.message ?: e.javaClass.simpleName}", e)
            } finally {
                runCatching { videoExtractor?.release() }
                runCatching { audioExtractor?.release() }
                runCatching { muxer?.release() }
            }
        }
    }

    /** 单输入转封装（mp4/flv -> mp4），保留所有轨，不重编码。 */
    suspend fun remux(src: File, out: File, onProgress: (Float) -> Unit = {}) {
        withContext(Dispatchers.IO) {
            requireReadable(src, "源文件")
            prepareOutput(out)

            var extractor: MediaExtractor? = null
            var muxer: MediaMuxer? = null
            var muxerStarted = false
            try {
                val source = openExtractor(src)
                extractor = source
                val muxerLocal = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                muxer = muxerLocal

                val trackMap = LinkedHashMap<Int, Int>()
                var bufferSize = BUFFER_SIZE
                for (index in 0 until source.trackCount) {
                    val format = source.getTrackFormat(index)
                    // 保留所有轨：MP4 容器装不下的轨道（addTrack 抛异常）直接跳过
                    val outIndex = try {
                        muxerLocal.addTrack(format)
                    } catch (e: Exception) {
                        continue
                    }
                    source.selectTrack(index)
                    trackMap[index] = outIndex
                    bufferSize = maxOf(bufferSize, bufferSizeFor(format))
                }
                if (trackMap.isEmpty()) {
                    throw IllegalStateException("源文件里没有可封装的轨道：${src.name}")
                }

                muxerLocal.start()
                muxerStarted = true
                val samples = copySelectedTracks(source, muxerLocal, trackMap, bufferSize, src.length(), onProgress)
                if (samples == 0L) throw IllegalStateException("没有读到任何可写入的样本：${src.name}")
                muxerLocal.stop()
                muxerStarted = false
                onProgress(1f)
            } catch (e: CancellationException) {
                runCatching { if (muxerStarted) muxer?.stop() }
                runCatching { out.delete() }
                throw e
            } catch (e: Exception) {
                runCatching { if (muxerStarted) muxer?.stop() }
                runCatching { out.delete() }
                throw IllegalStateException("转封装失败：${e.message ?: e.javaClass.simpleName}", e)
            } finally {
                runCatching { extractor?.release() }
                runCatching { muxer?.release() }
            }
        }
    }

    /** 把第一条音频轨原样拷进 .m4a，不重编码。 */
    suspend fun extractAudio(src: File, out: File, onProgress: (Float) -> Unit = {}) {
        withContext(Dispatchers.IO) {
            requireReadable(src, "源文件")
            prepareOutput(out)

            var extractor: MediaExtractor? = null
            var muxer: MediaMuxer? = null
            var muxerStarted = false
            try {
                val source = openExtractor(src)
                extractor = source
                val audioTrack = findTrack(source, AUDIO_MIME_PREFIX)
                    ?: throw IllegalStateException("源文件里没有找到音频轨：${src.name}")
                val format = source.getTrackFormat(audioTrack)
                source.selectTrack(audioTrack)

                val muxerLocal = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                muxer = muxerLocal
                val outIndex = muxerLocal.addTrack(format)
                muxerLocal.start()
                muxerStarted = true

                val samples = copySelectedTracks(
                    source,
                    muxerLocal,
                    mapOf(audioTrack to outIndex),
                    bufferSizeFor(format),
                    src.length(),
                    onProgress
                )
                if (samples == 0L) throw IllegalStateException("音频轨里没有可写入的样本：${src.name}")
                muxerLocal.stop()
                muxerStarted = false
                onProgress(1f)
            } catch (e: CancellationException) {
                runCatching { if (muxerStarted) muxer?.stop() }
                runCatching { out.delete() }
                throw e
            } catch (e: Exception) {
                runCatching { if (muxerStarted) muxer?.stop() }
                runCatching { out.delete() }
                throw IllegalStateException("提取音频失败：${e.message ?: e.javaClass.simpleName}", e)
            } finally {
                runCatching { extractor?.release() }
                runCatching { muxer?.release() }
            }
        }
    }

    /** 单 extractor 多轨拷贝：extractor 自己按时间戳交错，直接顺序写。返回写入的样本数。 */
    private suspend fun copySelectedTracks(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        trackMap: Map<Int, Int>,
        bufferSize: Int,
        totalBytes: Long,
        onProgress: (Float) -> Unit
    ): Long {
        val buffer = ByteBuffer.allocateDirect(bufferSize)
        val info = MediaCodec.BufferInfo()
        val denominator = totalBytes.coerceAtLeast(1L)
        var bytes = 0L
        var samples = 0L
        while (true) {
            coroutineContext.ensureActive()
            buffer.clear()
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            val muxerIndex = trackMap[extractor.sampleTrackIndex]
            if (muxerIndex == null) {
                extractor.advance()
                continue
            }
            if (size > buffer.capacity()) {
                throw IllegalStateException("单个样本 ${size} 字节超过缓冲区 ${buffer.capacity()} 字节")
            }
            buffer.position(0)
            buffer.limit(size)
            info.offset = 0
            info.size = size
            info.presentationTimeUs = extractor.sampleTime
            info.flags = sampleFlags(extractor)
            muxer.writeSampleData(muxerIndex, buffer, info)
            bytes += size
            samples++
            onProgress((bytes.toFloat() / denominator).coerceIn(0f, 1f))
            extractor.advance()
        }
        return samples
    }

    private fun openExtractor(file: File): MediaExtractor {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
        } catch (e: Exception) {
            runCatching { extractor.release() }
            throw IllegalStateException("无法打开文件：${file.name}（${e.message ?: e.javaClass.simpleName}）", e)
        }
        return extractor
    }

    private fun findTrack(extractor: MediaExtractor, mimePrefix: String): Int? {
        for (index in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith(mimePrefix)) return index
        }
        return null
    }

    private fun bufferSizeFor(format: MediaFormat): Int {
        val maxInputSize = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
            runCatching { format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }.getOrDefault(0)
        } else {
            0
        }
        return maxOf(BUFFER_SIZE, maxInputSize)
    }

    private fun requireReadable(file: File, what: String) {
        if (!file.isFile) throw IllegalArgumentException("${what}不存在：${file.absolutePath}")
        if (!file.canRead()) throw IllegalArgumentException("${what}不可读：${file.absolutePath}")
    }

    private fun prepareOutput(out: File) {
        out.parentFile?.mkdirs()
        if (out.exists() && !out.delete()) {
            throw IllegalStateException("无法删除已存在的输出文件：${out.absolutePath}")
        }
    }

    /** mergeVideoAudio 里单个轨的读取器：各自持有缓冲区，按 presentationTimeUs 交错写。 */
    private class TrackReader(
        private val extractor: MediaExtractor,
        private val muxerTrackIndex: Int,
        bufferSize: Int
    ) {
        private val buffer: ByteBuffer = ByteBuffer.allocateDirect(bufferSize)

        var size: Int = -1
            private set
        var timeUs: Long = 0L
            private set
        var flags: Int = 0
            private set
        var hasSample: Boolean = false
            private set
        var bytesWritten: Long = 0L
            private set
        var samplesWritten: Long = 0L
            private set

        fun seekToStart() {
            extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
        }

        fun load(): Boolean {
            buffer.clear()
            val read = extractor.readSampleData(buffer, 0)
            if (read < 0) {
                hasSample = false
                size = -1
                return false
            }
            if (read > buffer.capacity()) {
                throw IllegalStateException("单个样本 ${read} 字节超过缓冲区 ${buffer.capacity()} 字节")
            }
            size = read
            timeUs = extractor.sampleTime
            flags = sampleFlags(extractor)
            hasSample = true
            return true
        }

        fun writeTo(muxer: MediaMuxer, info: MediaCodec.BufferInfo) {
            buffer.position(0)
            buffer.limit(size)
            info.offset = 0
            info.size = size
            info.presentationTimeUs = timeUs
            info.flags = flags
            muxer.writeSampleData(muxerTrackIndex, buffer, info)
            bytesWritten += size
            samplesWritten++
        }

        fun advanceAndLoad(): Boolean {
            extractor.advance()
            return load()
        }
    }
}
