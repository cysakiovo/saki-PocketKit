package com.saki.videocut.enhance

import java.nio.ByteBuffer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 镜头切换检测单测（纯 JVM）。
 * 重点覆盖新加的容量校验：fillGrid 用绝对索引 src.get(i) 读像素，
 * 容量不够时必须给出中文错误，而不是让 IndexOutOfBoundsException 冒到用户面前。
 */
class SceneDetectorTest {

    private val w = 64
    private val h = 36

    private fun frame(value: Int): ByteBuffer {
        val buf = ByteBuffer.allocate(w * h * 3)
        for (i in 0 until w * h) {
            buf.put(i * 3, value.toByte())
            buf.put(i * 3 + 1, value.toByte())
            buf.put(i * 3 + 2, value.toByte())
        }
        return buf
    }

    @Test
    fun identicalFramesAreNotCut() {
        val d = SceneDetector()
        assertFalse(d.isCut(frame(40), frame(40), w, h))
    }

    @Test
    fun hardCutIsDetected() {
        val d = SceneDetector()
        assertTrue(d.isCut(frame(0), frame(255), w, h))
    }

    @Test
    fun smallLocalChangeIsNotCut() {
        val d = SceneDetector()
        val a = frame(40)
        val b = frame(40)
        // 只改左上角几个字节：达不到硬切阈值，也不满足「过半网格变化」
        for (i in 0 until 12) b.put(i, 200.toByte())
        assertFalse(d.isCut(a, b, w, h))
    }

    @Test
    fun tooSmallBufferThrowsChineseError() {
        val d = SceneDetector()
        val tiny = ByteBuffer.allocate(100)
        try {
            d.isCut(tiny, frame(0), w, h)
            fail("容量不足应当抛 EnhanceException")
        } catch (e: EnhanceException) {
            assertTrue(e.message!!.contains("容量不足"))
        }
    }

    @Test
    fun zeroSizeReturnsFalse() {
        val d = SceneDetector()
        assertFalse(d.isCut(ByteBuffer.allocate(0), ByteBuffer.allocate(0), 0, 0))
    }
}
