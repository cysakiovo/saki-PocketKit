package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.*
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 通用解析器的时长单位回归测试。
 *
 * 起因：快手 8 秒的短视频页面里写的是 8000（毫秒），按秒显示成了 2:13:20。
 * 这里的用例覆盖「秒 / 毫秒 / 整千 / ISO8601 / mm:ss」几种写法。
 */
class GenericDurationTest {

    @Test
    fun millisInSecondsField() {
        // 8000 毫秒 = 8 秒，不是 8000 秒
        assertEquals(8, GenericExtractor.pickDuration("""{"duration":8000}"""))
    }

    @Test
    fun plainSecondsKept() {
        assertEquals(213, GenericExtractor.pickDuration("""{"duration":213}"""))
        assertEquals(1200, GenericExtractor.pickDuration("""{"duration":1200}"""))
    }

    @Test
    fun millisKey() {
        assertEquals(8, GenericExtractor.pickDuration("""{"durationMs":8000}"""))
        assertEquals(65, GenericExtractor.pickDuration("""{"durationMillis":65120}"""))
    }

    @Test
    fun iso8601() {
        assertEquals(62, GenericExtractor.pickDuration("""{"duration":"PT1M2S"}"""))
        assertEquals(3723, GenericExtractor.pickDuration("""{"duration":"PT1H2M3S"}"""))
    }

    @Test
    fun colonFormat() {
        assertEquals(3723, GenericExtractor.pickDuration("""{"duration":"01:02:03"}"""))
        assertEquals(83, GenericExtractor.pickDuration("""{"duration":"01:23"}"""))
    }

    @Test
    fun hugeValueIsMillis() {
        assertEquals(3600, GenericExtractor.pickDuration("""{"duration":3600000}"""))
    }

    @Test
    fun videoDurationVariants() {
        assertEquals(8, GenericExtractor.pickDuration("""{"video_duration":8000}"""))
        assertEquals(8, GenericExtractor.pickDuration("""{"videoDuration":8000}"""))
        assertEquals(8, GenericExtractor.pickDuration("""{"playDuration":8000}"""))
    }

    @Test
    fun htmlVideoAttribute() {
        // <video duration="8.0"> 是秒
        assertEquals(8, GenericExtractor.pickDuration("""<video src="a.mp4" duration="8.0">"""))
    }

    @Test
    fun outOfRangeBecomesZero() {
        assertEquals(0, GenericExtractor.parseDurationValue("0"))
        assertEquals(0, GenericExtractor.parseDurationValue(""))
        assertEquals(0, GenericExtractor.parseDurationValue("abc"))
    }
}
