package com.saki.videocut.enhance

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** 预估与帧数换算纯函数单测（纯 JVM）。 */
class EnhanceMathTest {

    private fun info(
        width: Int = 1920,
        height: Int = 1080,
        rotation: Int = 0,
        fps: Float = 30f,
        durationMs: Long = 10_000L
    ) = SourceInfo(
        width = width,
        height = height,
        rotation = rotation,
        fps = fps,
        nominalFps = fps,
        isVfr = false,
        durationMs = durationMs,
        videoBitrate = 2_000_000L,
        hasAudio = true,
        codecName = "test",
        sampleCount = 300
    )

    private fun job(
        targetFps: Float = 0f,
        upscaleFactor: Float = 0f,
        previewSeconds: Int = 0
    ) = EnhanceJob(
        input = File("in.mp4"),
        targetFps = targetFps,
        upscaleFactor = upscaleFactor,
        previewSeconds = previewSeconds
    )

    @Test
    fun gcdHandlesZeroAndCommonCases() {
        assertEquals(6, EnhanceMath.gcd(12, 18))
        assertEquals(300, EnhanceMath.gcd(300, 600))
        assertEquals(1, EnhanceMath.gcd(0, 0))
    }

    @Test
    fun syntheticPerSecondSkipsSourceFrames() {
        assertEquals(30, EnhanceMath.syntheticPerSecond(30f, 60f))
        assertEquals(48, EnhanceMath.syntheticPerSecond(24f, 60f))
        assertEquals(0, EnhanceMath.syntheticPerSecond(30f, 30f))
        assertEquals(0, EnhanceMath.syntheticPerSecond(60f, 30f))
    }

    @Test
    fun outputSizeSwapsOnRotationAndAlignsEven() {
        assertEquals(3840 to 2160, EnhanceMath.outputSize(info(), 2f))
        assertEquals(2160 to 3840, EnhanceMath.outputSize(info(rotation = 90), 2f))
        assertEquals(1920 to 1080, EnhanceMath.outputSize(info(), 0f))
        assertEquals(1080 to 720, EnhanceMath.outputSize(info(width = 1081, height = 721), 0f))
    }

    @Test
    fun estimateInterpolateOnly() {
        val e = EnhanceMath.estimate(info(), job(targetFps = 60f), 100f, 2_000_000L)
        assertEquals(30.0, e.srcFps.toDouble(), 0.001)
        assertEquals(60.0, e.dstFps.toDouble(), 0.001)
        assertEquals(30, e.syntheticPerSecond)
        assertEquals(600, e.totalOutFrames)
        assertEquals(300, e.totalSyntheticFrames)
        assertEquals(30.0, e.seconds.toDouble(), 0.001)
        assertEquals(1920, e.outWidth)
        assertEquals(1080, e.outHeight)
        assertEquals(5_131_072L, e.estBytes)
    }

    @Test
    fun estimatePreviewSecondsClipsDuration() {
        val e = EnhanceMath.estimate(info(), job(targetFps = 60f, previewSeconds = 5), 100f, 2_000_000L)
        assertEquals(300, e.totalOutFrames)
        assertEquals(150, e.totalSyntheticFrames)
        assertEquals(15.0, e.seconds.toDouble(), 0.001)
        assertEquals(2_631_072L, e.estBytes)
    }

    @Test
    fun estimateUpscaleCountsEveryOutputFrame() {
        val e = EnhanceMath.estimate(info(), job(upscaleFactor = 2f), 100f, 2_000_000L)
        assertEquals(0, e.syntheticPerSecond)
        assertEquals(300, e.totalOutFrames)
        assertEquals(0, e.totalSyntheticFrames)
        assertEquals(30.0, e.seconds.toDouble(), 0.001)
        assertEquals(3840, e.outWidth)
        assertEquals(2160, e.outHeight)
        assertEquals(10_131_072L, e.estBytes)
    }
}
