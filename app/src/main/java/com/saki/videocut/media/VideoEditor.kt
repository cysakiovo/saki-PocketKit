@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package com.saki.videocut.media

import android.content.Context
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.Spannable
import android.text.SpannableString
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.Crop
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.OverlaySettings
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.effect.TextOverlay
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

/**
 * 基于 Media3 Transformer 1.5.1 的视频剪辑导出。
 *
 * 所有效果都是默认值时走 [Muxer.remux] 不重编码；否则用 Transformer 重新编码成 H.264 + AAC。
 */
class VideoEditor(private val context: Context) {

    companion object {
        private const val PROGRESS_INTERVAL_MS = 100L
        private const val MIN_SPEED = 0.25f
        private const val MAX_SPEED = 4f
        private const val MAX_VOLUME = 2f
        private const val MAX_AUDIO_CHANNELS = 8
        private const val WATERMARK_HEIGHT_RATIO = 0.06f
        private const val WATERMARK_FRAME_ANCHOR_X = 0.92f
        private const val WATERMARK_FRAME_ANCHOR_Y = -0.88f
        private const val WATERMARK_ALPHA = 0.92f
    }

    @Volatile
    private var currentTransformer: Transformer? = null

    @Volatile
    private var cancelled: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())

    /** 取消正在进行的 export / concat（幂等，可从任意线程调用）。 */
    fun cancel() {
        cancelled = true
        val transformer = currentTransformer ?: return
        mainHandler.post { runCatching { transformer.cancel() } }
    }

    /** 按 spec 处理 src，输出 MP4（H.264 + AAC）。 */
    suspend fun export(src: File, spec: EditSpec, out: File, onProgress: (Float) -> Unit = {}): File {
        requireReadable(src, "输入视频")
        if (runCatching { src.canonicalPath == out.canonicalPath }.getOrDefault(false)) {
            throw IllegalArgumentException("输出文件不能与输入视频相同")
        }
        cancelled = false
        if (spec.isPassthrough) {
            // 快速路径：所有效果都不需要，不重编码
            try {
                Muxer.remux(src, out) { progress ->
                    if (cancelled) throw CancellationException("导出已取消")
                    onProgress(progress)
                }
            } catch (e: CancellationException) {
                out.delete()
                throw e
            }
            onProgress(1f)
            return out
        }
        val editedMediaItem = withContext(Dispatchers.IO) { buildEditedMediaItem(src, spec) }
        runTransformer(out, onProgress) { transformer ->
            transformer.start(editedMediaItem, out.absolutePath)
        }
        return out
    }

    /** 把多个视频按顺序拼成一个 MP4（要求各文件轨布局一致）。 */
    suspend fun concat(sources: List<File>, out: File, onProgress: (Float) -> Unit = {}): File {
        if (sources.isEmpty()) throw IllegalArgumentException("拼接至少需要一个视频文件")
        sources.forEach { requireReadable(it, "拼接输入文件") }
        cancelled = false
        val composition = withContext(Dispatchers.IO) {
            val items = sources.map { file ->
                EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(file))).build()
            }
            val sequence = EditedMediaItemSequence.Builder(items).build()
            Composition.Builder(sequence)
                .experimentalSetForceAudioTrack(true)
                .build()
        }
        runTransformer(out, onProgress) { transformer ->
            transformer.start(composition, out.absolutePath)
        }
        return out
    }

    /** 创建 Transformer、启动、轮询进度，全部在主线程；协程取消时取消 Transformer。 */
    private suspend fun runTransformer(
        out: File,
        onProgress: (Float) -> Unit,
        start: (Transformer) -> Unit
    ) {
        coroutineScope {
            out.parentFile?.mkdirs()
            if (out.exists() && !out.delete()) {
                throw IllegalStateException("无法删除已存在的输出文件：${out.absolutePath}")
            }
            val poller = launch(Dispatchers.Main) {
                val holder = ProgressHolder()
                while (isActive) {
                    delay(PROGRESS_INTERVAL_MS)
                    val transformer = currentTransformer ?: continue
                    val state = runCatching { transformer.getProgress(holder) }
                        .getOrDefault(Transformer.PROGRESS_STATE_UNAVAILABLE)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress((holder.progress / 100f).coerceIn(0f, 1f))
                    }
                }
            }
            try {
                withContext(Dispatchers.Main) {
                    suspendCancellableCoroutine<Unit> { cont ->
                        val listener = object : Transformer.Listener {
                            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                if (cont.isActive) cont.resume(Unit)
                            }

                            override fun onError(
                                composition: Composition,
                                exportResult: ExportResult,
                                exportException: ExportException
                            ) {
                                if (cont.isActive) {
                                    cont.resumeWithException(
                                        IllegalStateException(
                                            "导出失败：${exportException.message ?: exportException.javaClass.simpleName}",
                                            exportException
                                        )
                                    )
                                }
                            }
                        }
                        val transformer = Transformer.Builder(context)
                            .setVideoMimeType(MimeTypes.VIDEO_H264)
                            .setAudioMimeType(MimeTypes.AUDIO_AAC)
                            .addListener(listener)
                            .build()
                        currentTransformer = transformer
                        cont.invokeOnCancellation {
                            runCatching { transformer.cancel() }
                        }
                        try {
                            start(transformer)
                        } catch (t: Throwable) {
                            if (cont.isActive) {
                                cont.resumeWithException(
                                    IllegalStateException(
                                        "无法启动导出：${t.message ?: t.javaClass.simpleName}",
                                        t
                                    )
                                )
                            }
                        }
                    }
                }
                onProgress(1f)
            } catch (e: CancellationException) {
                out.delete()
                throw e
            } catch (e: Exception) {
                out.delete()
                throw e
            } finally {
                poller.cancel()
                currentTransformer = null
            }
        }
    }

    /** 组装 MediaItem（剪辑区间）+ Effects（画面/音频效果）。 */
    private fun buildEditedMediaItem(src: File, spec: EditSpec): EditedMediaItem {
        validate(spec)
        val info = probeVideo(src)
        // 解码器会按源文件的 rotation 元数据把帧转成显示方向，所以效果看到的是显示尺寸
        var frameWidth = info.displayWidth
        var frameHeight = info.displayHeight

        val mediaItemBuilder = MediaItem.Builder().setUri(Uri.fromFile(src))
        if (spec.startMs > 0L || spec.endMs >= 0L) {
            val clipping = MediaItem.ClippingConfiguration.Builder()
            if (spec.startMs > 0L) clipping.setStartPositionMs(spec.startMs)
            if (spec.endMs >= 0L) clipping.setEndPositionMs(spec.endMs)
            mediaItemBuilder.setClippingConfiguration(clipping.build())
        }

        val videoEffects = mutableListOf<Effect>()
        val audioProcessors = mutableListOf<AudioProcessor>()

        // 1) 裁画面：按目标宽高比居中裁剪
        if (spec.cropAspect > 0f) {
            val sourceAspect = frameWidth.toFloat() / frameHeight.toFloat()
            if (spec.cropAspect < sourceAspect) {
                val ratio = spec.cropAspect / sourceAspect
                if (ratio < 0.999f) {
                    videoEffects += Crop(-ratio, ratio, -1f, 1f)
                    frameWidth = (frameWidth * ratio).roundToInt().coerceAtLeast(1)
                }
            } else {
                val ratio = sourceAspect / spec.cropAspect
                if (ratio < 0.999f) {
                    videoEffects += Crop(-1f, 1f, -ratio, ratio)
                    frameHeight = (frameHeight * ratio).roundToInt().coerceAtLeast(1)
                }
            }
        }

        // 2) 旋转 / 水平镜像
        val rotation = normalizeRotation(spec.rotateDegrees)
        if (rotation != 0 || spec.flipHorizontal) {
            val transformation = ScaleAndRotateTransformation.Builder()
            if (spec.flipHorizontal) transformation.setScale(-1f, 1f)
            if (rotation != 0) transformation.setRotationDegrees(rotation.toFloat())
            videoEffects += transformation.build()
            if (rotation == 90 || rotation == 270) {
                val swapped = frameWidth
                frameWidth = frameHeight
                frameHeight = swapped
            }
        }

        // 3) 缩放到目标高度
        if (spec.targetHeight > 0) {
            val scale = spec.targetHeight.toFloat() / frameHeight.toFloat()
            frameWidth = (frameWidth * scale).roundToInt().coerceAtLeast(1)
            frameHeight = spec.targetHeight
            videoEffects += Presentation.createForHeight(spec.targetHeight)
        }

        // 4) 调色
        if (spec.brightness != 0f) {
            videoEffects += Brightness(spec.brightness.coerceIn(-1f, 1f))
        }
        if (spec.contrast != 1f) {
            videoEffects += Contrast(contrastToMedia3(spec.contrast))
        }
        if (spec.saturation != 1f) {
            videoEffects += HslAdjustment.Builder()
                .adjustSaturation(((spec.saturation - 1f) * 100f).coerceIn(-100f, 100f))
                .build()
        }

        if (!spec.mute) {
            // 5) 变速：视频用 SpeedChangeEffect，音频用 SonicAudioProcessor
            if (spec.speed != 1f) {
                val speed = spec.speed.coerceIn(MIN_SPEED, MAX_SPEED)
                videoEffects += SpeedChangeEffect(speed)
                val sonic = SonicAudioProcessor()
                sonic.setSpeed(speed)
                audioProcessors += sonic
            }
            // 6) 音量：ChannelMixingAudioProcessor + 逐声道缩放矩阵
            if (spec.volume != 1f) {
                val volume = spec.volume.coerceIn(0f, MAX_VOLUME)
                val mixing = ChannelMixingAudioProcessor()
                for (channels in 1..MAX_AUDIO_CHANNELS) {
                    mixing.putChannelMixingMatrix(
                        ChannelMixingMatrix.create(channels, channels).scaleBy(volume)
                    )
                }
                audioProcessors += mixing
            }
        }

        // 7) 文字水印
        if (spec.watermarkText.isNotEmpty()) {
            videoEffects += buildWatermarkEffect(spec.watermarkText, frameHeight)
        }

        val itemBuilder = EditedMediaItem.Builder(mediaItemBuilder.build())
        if (spec.mute) itemBuilder.setRemoveAudio(true)
        if (videoEffects.isNotEmpty() || audioProcessors.isNotEmpty()) {
            itemBuilder.setEffects(Effects(audioProcessors, videoEffects))
        }
        return itemBuilder.build()
    }

    /** TextOverlay 字号固定 100px，只能用 OverlaySettings.setScale 控制最终大小。 */
    private fun buildWatermarkEffect(text: String, outputHeight: Int): Effect {
        val textHeightPx = outputHeight.coerceAtLeast(1) * WATERMARK_HEIGHT_RATIO
        val scale = (textHeightPx / TextOverlay.TEXT_SIZE_PIXELS).coerceIn(0.02f, 8f)
        val settings = OverlaySettings.Builder()
            .setBackgroundFrameAnchor(WATERMARK_FRAME_ANCHOR_X, WATERMARK_FRAME_ANCHOR_Y)
            .setOverlayFrameAnchor(1f, -1f)
            .setScale(scale, scale)
            .setAlphaScale(WATERMARK_ALPHA)
            .build()
        val spannable = SpannableString(text).apply {
            setSpan(ForegroundColorSpan(Color.WHITE), 0, length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(
                BackgroundColorSpan(Color.argb(120, 0, 0, 0)),
                0,
                length,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        val overlays: List<TextureOverlay> = listOf(TextOverlay.createStaticTextOverlay(spannable, settings))
        return OverlayEffect(overlays)
    }

    /** Media3 的 Contrast 因子是 (1 + c) / (1.0001 - c)，这里把 0..2（1 为不变）反解成 c。 */
    private fun contrastToMedia3(contrast: Float): Float {
        val k = contrast.coerceIn(0f, 2f)
        return ((1.0001f * k - 1f) / (1f + k)).coerceIn(-1f, 1f)
    }

    private fun normalizeRotation(degrees: Int): Int {
        val normalized = ((degrees % 360) + 360) % 360
        if (normalized % 90 != 0) {
            throw IllegalArgumentException("旋转角度只支持 0/90/180/270，当前为 ${degrees}")
        }
        return normalized
    }

    private fun validate(spec: EditSpec) {
        if (spec.startMs >= 0L && spec.endMs >= 0L && spec.endMs <= spec.startMs) {
            throw IllegalArgumentException("剪辑终点（${spec.endMs}ms）必须大于起点（${spec.startMs}ms）")
        }
        if (spec.cropAspect < 0f) throw IllegalArgumentException("裁剪宽高比不能为负：${spec.cropAspect}")
        if (spec.targetHeight < 0) throw IllegalArgumentException("目标高度不能为负：${spec.targetHeight}")
        if (spec.speed <= 0f) throw IllegalArgumentException("变速倍率必须大于 0：${spec.speed}")
        if (spec.volume < 0f) throw IllegalArgumentException("音量不能为负：${spec.volume}")
        normalizeRotation(spec.rotateDegrees)
    }

    private fun requireReadable(file: File, what: String) {
        if (!file.isFile) throw IllegalArgumentException("${what}不存在：${file.absolutePath}")
        if (!file.canRead()) throw IllegalArgumentException("${what}不可读：${file.absolutePath}")
    }

    private data class VideoInfo(val width: Int, val height: Int, val rotationDegrees: Int) {
        val displayWidth: Int get() = if (rotationDegrees % 180 == 0) width else height
        val displayHeight: Int get() = if (rotationDegrees % 180 == 0) height else width
    }

    private fun probeVideo(src: File): VideoInfo {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(src.absolutePath)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0
            if (width <= 0 || height <= 0) {
                throw IllegalStateException("无法读取视频尺寸：${src.name}")
            }
            return VideoInfo(width, height, rotation)
        } catch (e: IllegalStateException) {
            throw e
        } catch (e: Exception) {
            throw IllegalStateException(
                "无法读取视频信息：${src.name}（${e.message ?: e.javaClass.simpleName}）",
                e
            )
        } finally {
            runCatching { retriever.release() }
        }
    }
}
