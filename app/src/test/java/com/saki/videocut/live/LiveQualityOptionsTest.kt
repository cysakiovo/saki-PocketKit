package com.saki.videocut.live

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveQualityOptionsTest {

    private fun stream(url: String, quality: String) =
        LiveStream(url = url, mimeType = LiveHttp.HLS_MIME, quality = quality)

    @Test
    fun dedupesSameQualityAndKeepsFirstLineIndex() {
        val streams = listOf(
            stream("https://cdn1.example/a.m3u8", "原画"),
            stream("https://cdn2.example/a.m3u8", "原画"),
            stream("https://cdn3.example/b.m3u8", "高清"),
            stream("https://cdn4.example/c.m3u8", "原画"),
            stream("https://cdn5.example/d.m3u8", "标清")
        )
        assertEquals(
            listOf(
                LiveQualityOption("原画", 0),
                LiveQualityOption("高清", 2),
                LiveQualityOption("标清", 4)
            ),
            liveQualityOptions(streams, "自动")
        )
    }

    @Test
    fun blankQualityUsesAutoLabel() {
        val streams = listOf(
            stream("https://cdn1.example/a.m3u8", ""),
            stream("https://cdn2.example/b.m3u8", "  "),
            stream("https://cdn3.example/c.m3u8", "高清")
        )
        assertEquals(
            listOf(
                LiveQualityOption("自动", 0),
                LiveQualityOption("高清", 2)
            ),
            liveQualityOptions(streams, "自动")
        )
    }

    @Test
    fun emptyStreamsProduceEmptyOptions() {
        assertEquals(emptyList<LiveQualityOption>(), liveQualityOptions(emptyList(), "自动"))
    }
}
